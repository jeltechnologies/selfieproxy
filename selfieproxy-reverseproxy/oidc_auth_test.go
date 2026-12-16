package boringproxy

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"golang.org/x/oauth2"
)

const ssoTestDomain = "server.example.com"

func ssoTestAuthenticator(tunnel Tunnel) *OidcAuthenticator {
	return &OidcAuthenticator{
		adminDomain:  "admin.example.com",
		signingKey:   []byte("test-key"),
		idleTTL:      30 * time.Minute,
		maxTTL:       600 * time.Minute,
		oauth2Config: oauth2.Config{Endpoint: oauth2.Endpoint{AuthURL: "https://idp.example.com/authorize"}},
		lookupTunnel: func(domain string) (Tunnel, bool) { return tunnel, domain == ssoTestDomain },
	}
}

func sessionRequest(a *OidcAuthenticator, purpose tokenPurpose, loginAgo, seenAgo time.Duration) *http.Request {
	r := httptest.NewRequest(http.MethodGet, "https://"+ssoTestDomain+"/", nil)
	r.AddCookie(&http.Cookie{Name: ssoSessionCookieName, Value: a.signToken(purpose, ssoSessionClaims{
		Domain:   ssoTestDomain,
		LoginAt:  time.Now().Add(-loginAgo).Unix(),
		LastSeen: time.Now().Add(-seenAgo).Unix(),
	})})
	return r
}

func TestSessionLimits(t *testing.T) {
	tests := []struct {
		name              string
		tunnel            Tunnel
		loginAgo, seenAgo time.Duration
		want              bool
	}{
		{"default: active", Tunnel{}, 2 * time.Hour, 29 * time.Minute, true},
		{"default: idle too long", Tunnel{}, 2 * time.Hour, 31 * time.Minute, false},
		{"default: past the maximum", Tunnel{}, 601 * time.Minute, 0, false},
		{"shorter idle: active", Tunnel{SsoIdleMinutes: 5}, time.Hour, 4 * time.Minute, true},
		{"shorter idle: idle too long", Tunnel{SsoIdleMinutes: 5}, time.Hour, 6 * time.Minute, false},
		{"only idle set: maximum is inherited", Tunnel{SsoIdleMinutes: 5}, 601 * time.Minute, 0, false},
		{"longer idle and maximum", Tunnel{SsoIdleMinutes: 1440, SsoMaxMinutes: 2880}, 1500 * time.Minute, 1000 * time.Minute, true},
		{"shorter maximum: past it while active", Tunnel{SsoMaxMinutes: 60}, 61 * time.Minute, 0, false},
		{"only maximum set: idle is inherited", Tunnel{SsoMaxMinutes: 60}, 40 * time.Minute, 31 * time.Minute, false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			a := ssoTestAuthenticator(tc.tunnel)
			r := sessionRequest(a, purposeSession, tc.loginAgo, tc.seenAgo)
			if got := a.RequireAuth(httptest.NewRecorder(), r, ssoTestDomain); got != tc.want {
				t.Fatalf("RequireAuth = %v, want %v", got, tc.want)
			}
		})
	}
}

func TestChangedDefaultAppliesToExistingSessions(t *testing.T) {
	a := ssoTestAuthenticator(Tunnel{})
	r := sessionRequest(a, purposeSession, 2*time.Hour, 0)
	if _, ok := a.validSessionCookie(r, ssoTestDomain); !ok {
		t.Fatal("session should be valid under the original default")
	}
	a.maxTTL = time.Hour
	if _, ok := a.validSessionCookie(r, ssoTestDomain); ok {
		t.Fatal("a lowered default must end a session that is already past it")
	}
}

func TestActivityDoesNotMoveTheLoginTime(t *testing.T) {
	a := ssoTestAuthenticator(Tunnel{})
	r := sessionRequest(a, purposeSession, 2*time.Hour, 10*time.Minute)
	before, _ := a.validSessionCookie(r, ssoTestDomain)

	w := httptest.NewRecorder()
	a.RequireAuth(w, r, ssoTestDomain)
	next := httptest.NewRequest(http.MethodGet, "https://"+ssoTestDomain+"/", nil)
	next.AddCookie(w.Result().Cookies()[0])
	after, ok := a.validSessionCookie(next, ssoTestDomain)

	if !ok || after.LoginAt != before.LoginAt || after.LastSeen <= before.LastSeen {
		t.Fatalf("before %+v, after %+v", before, after)
	}
}

func authorizeRedirect(t *testing.T, a *OidcAuthenticator, returnTo string) *httptest.ResponseRecorder {
	t.Helper()
	w := httptest.NewRecorder()
	a.HandleAuthorize(w, httptest.NewRequest(http.MethodGet,
		"https://admin.example.com/oidc/authorize?domain="+ssoTestDomain+"&return_to="+url.QueryEscape(returnTo), nil))
	return w
}

// Without max_age the IdP's own session silently replaces the one a stricter limit ended.
func TestMaxAgeIsSentOnlyForStricterLimits(t *testing.T) {
	tests := []struct {
		name   string
		tunnel Tunnel
		want   string
	}{
		{"default", Tunnel{}, ""},
		{"longer", Tunnel{SsoIdleMinutes: 60, SsoMaxMinutes: 1200}, ""},
		{"shorter idle", Tunnel{SsoIdleMinutes: 5}, "300"},
		{"shorter maximum", Tunnel{SsoMaxMinutes: 60}, "3600"},
		{"both shorter", Tunnel{SsoIdleMinutes: 5, SsoMaxMinutes: 60}, "300"},
		{"longer idle, shorter maximum", Tunnel{SsoIdleMinutes: 60, SsoMaxMinutes: 120}, "7200"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			w := authorizeRedirect(t, ssoTestAuthenticator(tc.tunnel), "https://"+ssoTestDomain+"/")
			location, _ := url.Parse(w.Header().Get("Location"))
			if got := location.Query().Get("max_age"); got != tc.want {
				t.Fatalf("max_age = %q, want %q", got, tc.want)
			}
		})
	}
}

func TestLoginRecentEnough(t *testing.T) {
	now := time.Unix(10_000, 0)
	if !loginRecentEnough(9_700, 300, now) {
		t.Error("a login exactly max_age old must be accepted")
	}
	if loginRecentEnough(9_000, 300, now) {
		t.Error("a login well past max_age must be refused")
	}
}

// The state token is given to anyone who opens a protected page, before they log in.
func TestStateTokenCannotBeUsedToLogIn(t *testing.T) {
	a := ssoTestAuthenticator(Tunnel{})
	w := authorizeRedirect(t, a, "https://"+ssoTestDomain+"/")
	location, _ := url.Parse(w.Header().Get("Location"))
	state := location.Query().Get("state")
	if state == "" {
		t.Fatal("expected a state token")
	}

	w = httptest.NewRecorder()
	a.RequireAuth(w, httptest.NewRequest(http.MethodGet,
		"https://"+ssoTestDomain+"/?sso_token="+url.QueryEscape(state), nil), ssoTestDomain)
	if len(w.Result().Cookies()) != 0 {
		t.Fatal("a state token must never start a session")
	}
}

func TestRelayTokenStartsASession(t *testing.T) {
	a := ssoTestAuthenticator(Tunnel{})
	relay := a.signToken(purposeRelay, ssoRelayClaims{Domain: ssoTestDomain, Exp: time.Now().Add(time.Minute).Unix()})
	w := httptest.NewRecorder()
	a.RequireAuth(w, httptest.NewRequest(http.MethodGet,
		"https://"+ssoTestDomain+"/?sso_token="+url.QueryEscape(relay), nil), ssoTestDomain)
	if len(w.Result().Cookies()) != 1 {
		t.Fatal("a valid relay token must start a session")
	}
}

func TestOnlySessionTokensWorkAsCookies(t *testing.T) {
	a := ssoTestAuthenticator(Tunnel{})
	for _, purpose := range []tokenPurpose{purposeRelay, purposeState} {
		if _, ok := a.validSessionCookie(sessionRequest(a, purpose, 0, 0), ssoTestDomain); ok {
			t.Errorf("a %s token must not be accepted as a session cookie", purpose)
		}
	}
}

func TestReturnToMustMatchTheDomain(t *testing.T) {
	a := ssoTestAuthenticator(Tunnel{})
	for returnTo, want := range map[string]int{
		"https://" + ssoTestDomain + "/page?x=1":   http.StatusFound,
		"https://" + ssoTestDomain + ":443/":       http.StatusFound,
		"https://evil.test/":                       http.StatusBadRequest,
		"https://" + ssoTestDomain + "@evil.test/": http.StatusBadRequest,
		"http://" + ssoTestDomain + "/":            http.StatusBadRequest,
		"//evil.test/":                             http.StatusBadRequest,
	} {
		if got := authorizeRedirect(t, a, returnTo).Code; got != want {
			t.Errorf("return_to %q: status %d, want %d", returnTo, got, want)
		}
	}
}
