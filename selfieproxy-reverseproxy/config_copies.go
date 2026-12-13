package boringproxy

import (
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"strconv"
	"sync"
	"time"
)

// Automatic configuration copies: every homelab agent with a /backups folder downloads a full
// configuration export of this server once a day and keeps it, so the configuration survives
// this server becoming unreachable (see selfieproxy-portal/CLAUDE.md's "Automatic copies in
// homelabs", and agent_backup.go for the agent side). selfieproxy-portal builds the ZIP; this
// file only authenticates the agent, forwards the request to the portal over localhost, and
// remembers what each agent last reported so the portal can show it.

// ConfigCopyStatus is what an agent last reported about its copies. Kept in memory only, like
// agentLastSeen: agents report at least hourly, so it refills within an hour of a restart.
type ConfigCopyStatus struct {
	Status     string    `json:"status"`
	Detail     string    `json:"detail,omitempty"`
	SavedAt    string    `json:"saved_at,omitempty"`
	SizeBytes  int64     `json:"size_bytes"`
	KeyId      string    `json:"key_id,omitempty"`
	ReportedAt time.Time `json:"reported_at"`
}

type ConfigCopies struct {
	mutex    sync.Mutex
	statuses map[string]ConfigCopyStatus
}

func NewConfigCopies() *ConfigCopies {
	return &ConfigCopies{statuses: map[string]ConfigCopyStatus{}}
}

func (c *ConfigCopies) report(agent string, status ConfigCopyStatus) {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	c.statuses[agent] = status
}

func (c *ConfigCopies) All() map[string]ConfigCopyStatus {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	all := make(map[string]ConfigCopyStatus, len(c.statuses))
	for agent, status := range c.statuses {
		all[agent] = status
	}
	return all
}

var configCopyStatuses = map[string]bool{
	"ok": true, "key-replaced": true, "no-volume": true, "not-writable": true, "error": true,
}

const maxConfigCopyDetail = 300

// No overall timeout: a configuration export includes every Local Website's files and can take
// a while to stream to an agent on a slow uplink. The request's own context ends it when the
// agent goes away.
var portalExportClient = &http.Client{}

// agentFromToken accepts only an agent-scoped token -- configuration copies are for homelab
// agents, never for an admin or user token.
func (a *Api) agentFromToken(w http.ResponseWriter, r *http.Request) (string, bool) {
	token, err := extractToken("access_token", r)
	if err != nil {
		w.WriteHeader(401)
		io.WriteString(w, "No token provided")
		return "", false
	}
	tokenData, exists := a.db.GetTokenData(token)
	if !exists || tokenData.Agent == "" {
		w.WriteHeader(403)
		io.WriteString(w, "Not authorized")
		return "", false
	}
	return tokenData.Agent, true
}

// handleConfigurationExport streams the portal's export for the calling agent, with every
// credential encrypted to the public key (age1...) the agent passes as recipient.
func (a *Api) handleConfigurationExport(w http.ResponseWriter, r *http.Request) {
	if r.Method != "GET" {
		w.WriteHeader(405)
		io.WriteString(w, "Invalid method for /api/configuration-export")
		return
	}
	agent, ok := a.agentFromToken(w, r)
	if !ok {
		return
	}
	if a.config.portalPort == 0 || a.config.internalToken == "" {
		w.WriteHeader(503)
		io.WriteString(w, "Configuration copies are not available on this server")
		return
	}

	query := url.Values{}
	query.Set("recipient", r.URL.Query().Get("recipient"))
	query.Set("agent", agent)
	if r.URL.Query().Get("local_websites") == "true" {
		query.Set("localWebsites", "true")
	}
	portalUrl := fmt.Sprintf("http://127.0.0.1:%d/internal/configuration-export?%s", a.config.portalPort, query.Encode())

	req, err := http.NewRequestWithContext(r.Context(), "GET", portalUrl, nil)
	if err != nil {
		w.WriteHeader(500)
		return
	}
	req.Header.Set("X-Selfieproxy-Internal-Token", a.config.internalToken)

	resp, err := portalExportClient.Do(req)
	if err != nil {
		log.Printf("Configuration copy for homelab %s: portal unreachable: %v", agent, err)
		w.WriteHeader(503)
		io.WriteString(w, "Selfie Proxy is starting, please retry later")
		return
	}
	defer resp.Body.Close()

	for _, header := range []string{"Content-Type", "X-Selfieproxy-Primary-Domain", "X-Selfieproxy-Key-Id"} {
		if value := resp.Header.Get(header); value != "" {
			w.Header().Set(header, value)
		}
	}
	w.WriteHeader(resp.StatusCode)
	if _, err := io.Copy(w, resp.Body); err != nil {
		log.Printf("Configuration copy for homelab %s: transfer interrupted: %v", agent, err)
	}
}

// handleConfigurationExportStatus records what the agent last reported about its copies.
func (a *Api) handleConfigurationExportStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != "POST" {
		w.WriteHeader(405)
		io.WriteString(w, "Invalid method for /api/configuration-export/status")
		return
	}
	agent, ok := a.agentFromToken(w, r)
	if !ok {
		return
	}
	if err := r.ParseForm(); err != nil {
		w.WriteHeader(400)
		return
	}
	status := r.Form.Get("status")
	if !configCopyStatuses[status] {
		w.WriteHeader(400)
		io.WriteString(w, "Invalid status")
		return
	}
	detail := r.Form.Get("detail")
	if len(detail) > maxConfigCopyDetail {
		detail = detail[:maxConfigCopyDetail]
	}
	savedAt := r.Form.Get("saved_at")
	if savedAt != "" {
		if _, err := time.Parse(time.RFC3339, savedAt); err != nil {
			savedAt = ""
		}
	}
	size, _ := strconv.ParseInt(r.Form.Get("size_bytes"), 10, 64)
	keyId := r.Form.Get("key_id")
	if len(keyId) > 16 {
		keyId = keyId[:16]
	}

	a.configCopies.report(agent, ConfigCopyStatus{
		Status:     status,
		Detail:     detail,
		SavedAt:    savedAt,
		SizeBytes:  size,
		KeyId:      keyId,
		ReportedAt: time.Now().UTC(),
	})
	w.WriteHeader(204)
}
