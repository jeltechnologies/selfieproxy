package boringproxy

import (
	"context"
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
)

// fakeIdp answers the token endpoint, for both the code and the refresh_token grant.
type fakeIdp struct {
	calls  atomic.Int32
	status int
	body   map[string]any
	// claims go into an ID token added to body, if set.
	claims map[string]any
}

func (idp *fakeIdp) attach(t *testing.T, a *OidcAuthenticator) {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		idp.calls.Add(1)
		body := map[string]any{}
		for k, v := range idp.body {
			body[k] = v
		}
		if idp.claims != nil {
			claims := map[string]any{"iss": "https://idp.example.com", "aud": "selfieproxy", "exp": time.Now().Add(time.Hour).Unix()}
			for k, v := range idp.claims {
				claims[k] = v
			}
			payload, _ := json.Marshal(claims)
			signed := base64.RawURLEncoding.EncodeToString([]byte(`{"alg":"RS256"}`)) + "." + base64.RawURLEncoding.EncodeToString(payload)
			digest := sha256.Sum256([]byte(signed))
			sig, _ := rsa.SignPKCS1v15(rand.Reader, key, crypto.SHA256, digest[:])
			body["id_token"] = signed + "." + base64.RawURLEncoding.EncodeToString(sig)
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(idp.status)
		json.NewEncoder(w).Encode(body)
	}))
	t.Cleanup(server.Close)
	a.oauth2Config.Endpoint.TokenURL = server.URL
	a.oauth2Config.Endpoint.AuthStyle = oauth2.AuthStyleInParams
	a.verifier = oidc.NewVerifier("https://idp.example.com",
		&oidc.StaticKeySet{PublicKeys: []crypto.PublicKey{key.Public()}}, &oidc.Config{ClientID: "selfieproxy"})
}

func tokens(refreshToken string) map[string]any {
	return map[string]any{"access_token": "a", "token_type": "Bearer", "refresh_token": refreshToken}
}

func TestRegularCheck(t *testing.T) {
	refused := map[string]any{"error": "invalid_grant"}
	tests := []struct {
		name       string
		checkedAgo time.Duration
		idp        *fakeIdp
		want       bool
		wantCalls  int32
		wantKept   bool
	}{
		{"not due yet", 4 * time.Minute, &fakeIdp{status: 400, body: refused}, true, 0, true},
		{"still logged in", 6 * time.Minute, &fakeIdp{status: 200, body: tokens("new")}, true, 1, true},
		{"login ended", 6 * time.Minute, &fakeIdp{status: 400, body: refused}, false, 1, false},
		{"identity provider down", 6 * time.Minute, &fakeIdp{status: 503}, true, 1, true},
		{"identity provider down too long", 2 * time.Hour, &fakeIdp{status: 503}, false, 1, true},
		{"not a refusal of this user", 6 * time.Minute, &fakeIdp{status: 400, body: map[string]any{"error": "invalid_client"}}, true, 1, true},
		{"same user", 6 * time.Minute, &fakeIdp{status: 200, body: tokens("new"), claims: map[string]any{"sub": "alice", "is_admin": true}}, true, 1, true},
		{"another user", 6 * time.Minute, &fakeIdp{status: 200, body: tokens("new"), claims: map[string]any{"sub": "bob"}}, false, 1, false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			a := ssoTestAuthenticator()
			tc.idp.attach(t, a)
			r := recordedSessionRequest(a, purposeSession, time.Hour, 0, ssoSessionRecord{
				Subject: "alice", RefreshToken: "old", CheckedAt: time.Now().Add(-tc.checkedAgo).Unix()})

			// The second request must not cause a second check.
			for range 2 {
				if got := a.RequireAuth(httptest.NewRecorder(), r, Tunnel{Domain: ssoTestDomain}); got != tc.want {
					t.Fatalf("RequireAuth = %v, want %v", got, tc.want)
				}
			}
			if got := tc.idp.calls.Load(); got != tc.wantCalls {
				t.Errorf("%d calls to the identity provider, want %d", got, tc.wantCalls)
			}
			if _, kept := a.sessions.get("session-1"); kept != tc.wantKept {
				t.Errorf("session kept = %v, want %v", kept, tc.wantKept)
			}
		})
	}
}

func TestParallelRequestsShareOneCheckAndKeepTheNewToken(t *testing.T) {
	a := ssoTestAuthenticator()
	idp := &fakeIdp{status: 200, body: tokens("new")}
	idp.attach(t, a)
	r := recordedSessionRequest(a, purposeSession, time.Hour, 0, ssoSessionRecord{RefreshToken: "old"})
	a.sessions.entries["session-1"].CheckedAt = time.Now().Add(-10 * time.Minute).Unix()

	var wg sync.WaitGroup
	for range 20 {
		wg.Go(func() {
			if !a.RequireAuth(httptest.NewRecorder(), r, Tunnel{Domain: ssoTestDomain}) {
				t.Error("request refused")
			}
		})
	}
	wg.Wait()
	if got := idp.calls.Load(); got != 1 {
		t.Errorf("%d checks, want 1", got)
	}
	if session, _ := a.sessions.get("session-1"); session.RefreshToken != "new" {
		t.Errorf("refresh token %q, want the replaced one", session.RefreshToken)
	}
}

func TestLogoutEndsTheSessionItself(t *testing.T) {
	a := ssoTestAuthenticator()
	r := sessionRequest(a, purposeSession, 0, 0)
	oidcAuthHolder.Store(a)
	defer oidcAuthHolder.Store(nil)
	HandleLogout(httptest.NewRecorder(), r, "auth.example.com")
	if a.RequireAuth(httptest.NewRecorder(), r, Tunnel{Domain: ssoTestDomain}) {
		t.Fatal("a copy of the cookie must not work after logging out")
	}
}

func TestSessionsSurviveARestart(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sessions.json")
	store := loadSsoSessionStore(path)
	store.add("id", ssoSessionRecord{Domain: ssoTestDomain, RefreshToken: "r", Identity: &ssoIdentityClaims{}}, func(ssoSessionRecord) bool { return false })
	if session, ok := loadSsoSessionStore(path).get("id"); !ok || session.RefreshToken != "r" || session.checking == nil {
		t.Fatalf("got %+v, %v", session, ok)
	}
}

func TestCallback(t *testing.T) {
	login := func(age time.Duration) map[string]any {
		return map[string]any{"sub": "alice", "is_admin": true, "auth_time": time.Now().Add(-age).Unix()}
	}
	tests := []struct {
		name      string
		claims    map[string]any
		wantLogin bool
	}{
		{"recent login", login(time.Hour), true},
		// "Remember me" at the IdP: the password was typed long ago, which doesn't matter here.
		{"login remembered by the IdP", login(48 * time.Hour), true},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			a := ssoTestAuthenticator()
			(&fakeIdp{status: 200, body: tokens("r"), claims: tc.claims}).attach(t, a)
			state := a.signToken(purposeState, ssoStateClaims{Domain: ssoTestDomain, ReturnTo: "https://" + ssoTestDomain + "/page",
				Exp: time.Now().Add(time.Minute).Unix()})
			w := httptest.NewRecorder()
			a.HandleCallback(w, httptest.NewRequest(http.MethodGet, "https://admin.example.com/oidc/callback?code=c&state="+url.QueryEscape(state), nil))
			location, _ := url.Parse(w.Header().Get("Location"))
			if got := location.Query().Get("sso_token") != ""; got != tc.wantLogin {
				t.Fatalf("logged in = %v, want %v (%d %s)", got, tc.wantLogin, w.Code, w.Body)
			}
			if !tc.wantLogin {
				return
			}
			w = httptest.NewRecorder()
			a.RequireAuth(w, httptest.NewRequest(http.MethodGet, location.String(), nil), Tunnel{Domain: ssoTestDomain})
			next := httptest.NewRequest(http.MethodGet, "https://"+ssoTestDomain+"/page", nil)
			cookie := w.Result().Cookies()[0]
			if cookie.MaxAge != 0 || !cookie.Expires.IsZero() {
				t.Error("the session cookie must end with the browser")
			}
			next.AddCookie(cookie)
			if !a.RequireAuth(httptest.NewRecorder(), next, Tunnel{Domain: ssoTestDomain}) {
				t.Fatal("the new session must work")
			}
		})
	}
}

func TestCallbackShowsNonAdminsAPageToLogOut(t *testing.T) {
	a := ssoTestAuthenticator()
	a.portalDomain, a.consoleDomain = "portal.example.com", "console.example.com"
	(&fakeIdp{status: 200, body: tokens("r"), claims: map[string]any{"sub": "alice", "is_admin": false}}).attach(t, a)
	for _, domain := range []string{a.portalDomain, a.consoleDomain} {
		state := a.signToken(purposeState, ssoStateClaims{Domain: domain, ReturnTo: "https://" + domain + "/users",
			Exp: time.Now().Add(time.Minute).Unix()})
		w := httptest.NewRecorder()
		a.HandleCallback(w, httptest.NewRequest(http.MethodGet, "https://admin.example.com/oidc/callback?code=c&state="+url.QueryEscape(state), nil))
		if w.Code != http.StatusForbidden || !strings.HasPrefix(w.Header().Get("Content-Type"), "text/html") ||
			!strings.Contains(w.Body.String(), `href="/oidc/logout?return_to=https%3A%2F%2F`+domain+`%2F"`) {
			t.Errorf("%s: got %d %v %s", domain, w.Code, w.Header(), w.Body)
		}
	}
}

func TestRefreshKeepsNonAdminsOutOfThePortal(t *testing.T) {
	for _, claims := range []map[string]any{{"sub": "alice", "is_admin": false}, {"sub": "alice"}} {
		a := ssoTestAuthenticator()
		a.portalDomain = "portal.example.com"
		(&fakeIdp{status: 200, body: tokens("r"), claims: claims}).attach(t, a)
		if _, _, err := a.refresh(context.Background(), ssoSessionRecord{Domain: a.portalDomain, Subject: "alice", RefreshToken: "r"}); err != errLoginChanged {
			t.Fatalf("%v: err = %v", claims, err)
		}
	}
}

func TestRemoveSubjectEndsOnlyThatUsersSessions(t *testing.T) {
	a := ssoTestAuthenticator()
	r := recordedSessionRequest(a, purposeSession, time.Minute, 0, ssoSessionRecord{Subject: "alice", CheckedAt: time.Now().Unix()})
	a.sessions.add("bob-session", ssoSessionRecord{Domain: ssoTestDomain, Subject: "bob", Started: true}, func(ssoSessionRecord) bool { return false })

	if !a.RequireAuth(httptest.NewRecorder(), r, Tunnel{Domain: ssoTestDomain}) {
		t.Fatal("the session should work before it is ended")
	}
	if removed := a.sessions.removeSubject("alice"); removed != 1 {
		t.Fatalf("removed %d sessions, want 1", removed)
	}
	if a.RequireAuth(httptest.NewRecorder(), r, Tunnel{Domain: ssoTestDomain}) {
		t.Fatal("an ended session must not work any more")
	}
	if _, ok := a.sessions.get("bob-session"); !ok {
		t.Fatal("another user's session must stay")
	}
}
