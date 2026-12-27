package boringproxy

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func identityOf(admin bool, groups ...string) *ssoIdentityClaims {
	return &ssoIdentityClaims{IsAdmin: admin, GroupIds: groups}
}

func TestUserGroupsDecideWhoGetsIn(t *testing.T) {
	tests := []struct {
		name     string
		identity *ssoIdentityClaims
		groups   string
		want     bool
	}{
		{"admin, no groups on the server", identityOf(true), "", true},
		{"admin, other groups on the server", identityOf(true), "a\nb", true},
		{"one matching group", identityOf(false, "x", "b"), "a\nb", true},
		{"other group", identityOf(false, "c"), "a\nb", false},
		{"part of an id", identityOf(false, "a"), "ab\nba", false},
		{"no groups on the server", identityOf(false, "a"), "", false},
		{"user without groups", identityOf(false), "a", false},
		{"nobody in no group", identityOf(false), "", false},
		{"empty id never matches", identityOf(false, ""), "\n", false},
		{"no is_admin claim", &ssoIdentityClaims{}, "", false},
	}
	for _, tc := range tests {
		for _, websocket := range []bool{false, true} {
			a := ssoTestAuthenticator()
			r := recordedSessionRequest(a, purposeSession, time.Minute, 0, ssoSessionRecord{Identity: tc.identity})
			if websocket {
				r.Header.Set("Connection", "Upgrade")
				r.Header.Set("Upgrade", "websocket")
			}
			w := httptest.NewRecorder()
			if got := a.RequireAuth(w, r, Tunnel{Domain: ssoTestDomain, SsoGroups: tc.groups}); got != tc.want {
				t.Errorf("%s: %v, want %v", tc.name, got, tc.want)
			}
			if !tc.want && (w.Code != http.StatusForbidden || w.Header().Get("Location") != "" ||
				!strings.Contains(w.Body.String(), "/oidc/logout?return_to=https%3A%2F%2F"+ssoTestDomain)) {
				t.Errorf("%s: want the no access page, got %d %v", tc.name, w.Code, w.Header())
			}
			if _, kept := a.sessions.get("session-1"); !kept {
				t.Errorf("%s: the session must stay", tc.name)
			}
		}
	}
}

func TestRegularCheckUpdatesTheGroups(t *testing.T) {
	tests := []struct {
		name          string
		before, after string
		withIdToken   bool
		want          bool
	}{
		{"given", "a", "b", true, true},
		{"taken away", "b", "a", true, false},
		{"not repeated by the identity provider", "b", "", false, true},
	}
	for _, tc := range tests {
		a := ssoTestAuthenticator()
		idp := &fakeIdp{status: 200, body: tokens("new")}
		if tc.withIdToken {
			idp.claims = map[string]any{"sub": "alice", "is_admin": false, "group_ids": []string{tc.after}}
		}
		idp.attach(t, a)
		r := recordedSessionRequest(a, purposeSession, time.Hour, 0, ssoSessionRecord{Subject: "alice", RefreshToken: "old",
			Identity: identityOf(false, tc.before), CheckedAt: time.Now().Add(-6 * time.Minute).Unix()})
		if got := a.RequireAuth(httptest.NewRecorder(), r, Tunnel{Domain: ssoTestDomain, SsoGroups: "b"}); got != tc.want {
			t.Errorf("%s: %v, want %v", tc.name, got, tc.want)
		}
	}
}

// Nothing is known about what their users may open.
func TestSessionsFromBeforeUserGroupsAreDropped(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sessions.json")
	os.WriteFile(path, []byte(`{"old":{"domain":"d","subject":"alice","login_at":1,"started":true,"checked_at":1}}`), 0600)
	if _, exists := loadSsoSessionStore(path).get("old"); exists {
		t.Fatal("must be dropped")
	}

	store := loadSsoSessionStore(path)
	store.add("new", ssoSessionRecord{Identity: identityOf(false, "a")}, func(ssoSessionRecord) bool { return false })
	session, exists := loadSsoSessionStore(path).get("new")
	if !exists || session.Identity.mayUse(Tunnel{SsoGroups: ""}) || !session.Identity.mayUse(Tunnel{SsoGroups: "a"}) {
		t.Fatalf("groups must survive a restart: %+v", session)
	}
}
