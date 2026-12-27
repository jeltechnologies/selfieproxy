package boringproxy

import (
	"encoding/json"
	"log"
	"os"
	"sync"
	"time"
)

const (
	ssoSessionsFile = "selfieproxy_sso_sessions.json"
	// ssoRecheckInterval is how often a session in use is checked with the IdP, and so how
	// long a removed user, changed password or logout elsewhere can go unnoticed.
	ssoRecheckInterval = 5 * time.Minute
	// ssoRecheckBeforeRefusal is how recent the last check must be to refuse a user on a server
	// with an OIDC client. Not zero, so that reloading the page doesn't call the IdP every time.
	ssoRecheckBeforeRefusal = 10 * time.Second
	// ssoRecheckRetry spaces out attempts while the IdP can't be reached.
	ssoRecheckRetry = 30 * time.Second
	// ssoRecheckGrace is how long sessions keep working without a successful check, so that
	// a short outage of the IdP doesn't log everyone out.
	ssoRecheckGrace   = time.Hour
	ssoRecheckTimeout = 5 * time.Second
)

// ssoSessionRecord is the server-side half of a session. It exists so that a session can be
// ended before its limits, which a self-contained cookie can't, and so that the refresh token
// never reaches the browser.
type ssoSessionRecord struct {
	Domain  string `json:"domain"`
	Subject string `json:"subject"`
	// RefreshToken is what the regular check uses.
	RefreshToken string `json:"refresh_token,omitempty"`
	LoginAt      int64  `json:"login_at"`
	// Started is set once the relay token has been exchanged for the session cookie, which
	// can happen only once.
	Started   bool  `json:"started"`
	CheckedAt int64 `json:"checked_at"`
	// Identity is what the IdP last said about the user, at login or at a regular check. Nil in
	// records written before it existed, which are dropped when loaded.
	Identity *ssoIdentityClaims `json:"identity"`
}

type ssoSessionEntry struct {
	ssoSessionRecord
	nextAttempt int64
	// checking makes parallel requests share one check.
	checking *sync.Mutex
}

// ssoSessionStore keeps the session records, persisted so a restart doesn't log everyone out.
type ssoSessionStore struct {
	mu      sync.Mutex
	path    string
	entries map[string]*ssoSessionEntry
}

func loadSsoSessionStore(path string) *ssoSessionStore {
	s := &ssoSessionStore{path: path, entries: make(map[string]*ssoSessionEntry)}

	data, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return s
	}
	var records map[string]ssoSessionRecord
	if err == nil {
		err = json.Unmarshal(data, &records)
	}
	if err != nil {
		log.Printf("Could not read %s, everyone has to log in again: %s\n", path, err)
		return s
	}
	for id, record := range records {
		if record.Identity == nil {
			continue
		}
		s.entries[id] = &ssoSessionEntry{ssoSessionRecord: record, checking: &sync.Mutex{}}
	}
	return s
}

func (s *ssoSessionStore) get(id string) (ssoSessionEntry, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	entry, exists := s.entries[id]
	if !exists {
		return ssoSessionEntry{}, false
	}
	return *entry, true
}

// add stores a new session and drops the ones expired reports as over.
func (s *ssoSessionStore) add(id string, record ssoSessionRecord, expired func(ssoSessionRecord) bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for otherId, entry := range s.entries {
		if expired(entry.ssoSessionRecord) {
			delete(s.entries, otherId)
		}
	}
	s.entries[id] = &ssoSessionEntry{ssoSessionRecord: record, checking: &sync.Mutex{}}
	s.save()
}

// start turns a completed login into a running session, once.
func (s *ssoSessionStore) start(id, domain string) (ssoSessionRecord, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	entry, exists := s.entries[id]
	if !exists || entry.Started || entry.Domain != domain {
		return ssoSessionRecord{}, false
	}
	entry.Started = true
	s.save()
	return entry.ssoSessionRecord, true
}

// checked records a successful check. identity is nil if the IdP didn't repeat it. It does nothing
// if the session was ended meanwhile.
func (s *ssoSessionStore) checked(id, refreshToken string, identity *ssoIdentityClaims) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	entry, exists := s.entries[id]
	if !exists {
		return false
	}
	entry.RefreshToken = refreshToken
	if identity != nil {
		entry.Identity = identity
	}
	entry.CheckedAt = time.Now().Unix()
	entry.nextAttempt = 0
	s.save()
	return true
}

func (s *ssoSessionStore) checkFailed(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if entry, exists := s.entries[id]; exists {
		entry.nextAttempt = time.Now().Add(ssoRecheckRetry).Unix()
	}
}

func (s *ssoSessionStore) remove(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, exists := s.entries[id]; exists {
		delete(s.entries, id)
		s.save()
	}
}

// removeSubject ends every session of one user, on every domain, and reports how many there were.
func (s *ssoSessionStore) removeSubject(subject string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	removed := 0
	for id, entry := range s.entries {
		if entry.Subject == subject {
			delete(s.entries, id)
			removed++
		}
	}
	if removed > 0 {
		s.save()
	}
	return removed
}

// save is called with mu held. The file holds refresh tokens, hence 0600.
func (s *ssoSessionStore) save() {
	if s.path == "" {
		return
	}
	records := make(map[string]ssoSessionRecord, len(s.entries))
	for id, entry := range s.entries {
		records[id] = entry.ssoSessionRecord
	}
	data, err := json.Marshal(records)
	if err == nil {
		err = os.WriteFile(s.path+".tmp", data, 0600)
	}
	if err == nil {
		err = os.Rename(s.path+".tmp", s.path)
	}
	if err != nil {
		log.Printf("Could not save single sign on sessions: %s\n", err)
	}
}
