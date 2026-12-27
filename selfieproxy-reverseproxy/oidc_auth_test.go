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

func ssoTestAuthenticator() *OidcAuthenticator {
	return &OidcAuthenticator{
		adminDomain:  "admin.example.com",
		signingKey:   []byte("test-key"),
		idleTTL:      30 * time.Minute,
		maxTTL:       600 * time.Minute,
		sessions:     loadSsoSessionStore(""),
		oauth2Config: oauth2.Config{Endpoint: oauth2.Endpoint{AuthURL: "https://idp.example.com/authorize"}},
	}
}

func sessionRequest(a *OidcAuthenticator, purpose tokenPurpose, loginAgo, seenAgo time.Duration) *http.Request {
	return recordedSessionRequest(a, purpose, loginAgo, seenAgo, ssoSessionRecord{})
}

func recordedSessionRequest(a *OidcAuthenticator, purpose tokenPurpose, loginAgo, seenAgo time.Duration, record ssoSessionRecord) *http.Request {
	record.Domain = ssoTestDomain
	record.Started = true
	if record.Identity == nil {
		record.Identity = &ssoIdentityClaims{IsAdmin: true}
	}
	if record.CheckedAt == 0 {
		record.CheckedAt = time.Now().Unix()
	}
	record.LoginAt = time.Now().Add(-loginAgo).Unix()
	a.sessions.add("session-1", record, func(ssoSessionRecord) bool { return false })

	r := httptest.NewRequest(http.MethodGet, "https://"+ssoTestDomain+"/", nil)
	r.AddCookie(&http.Cookie{Name: ssoSessionCookieName, Value: a.signToken(purpose, ssoSessionClaims{
		SessionId: "session-1",
		Domain:    ssoTestDomain,
		LoginAt:   record.LoginAt,
		LastSeen:  time.Now().Add(-seenAgo).Unix(),
	})})
	return r
}

func TestSessionLimits(t *testing.T) {
	tests := []struct {
		name              string
		loginAgo, seenAgo time.Duration
		want              bool
	}{
		{"active", 2 * time.Hour, 29 * time.Minute, true},
		{"idle too long", 2 * time.Hour, 31 * time.Minute, false},
		{"past the maximum", 601 * time.Minute, 0, false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			a := ssoTestAuthenticator()
			r := sessionRequest(a, purposeSession, tc.loginAgo, tc.seenAgo)
			if got := a.RequireAuth(httptest.NewRecorder(), r, Tunnel{Domain: ssoTestDomain}); got != tc.want {
				t.Fatalf("RequireAuth = %v, want %v", got, tc.want)
			}
		})
	}
}

func TestChangedDefaultAppliesToExistingSessions(t *testing.T) {
	a := ssoTestAuthenticator()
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
	a := ssoTestAuthenticator()
	r := sessionRequest(a, purposeSession, 2*time.Hour, 10*time.Minute)
	before, _ := a.validSessionCookie(r, ssoTestDomain)

	w := httptest.NewRecorder()
	a.RequireAuth(w, r, Tunnel{Domain: ssoTestDomain})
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

func TestIdentityProviderIsToldWhichDomainIsOpened(t *testing.T) {
	w := authorizeRedirect(t, ssoTestAuthenticator(), "https://"+ssoTestDomain+"/")
	location, _ := url.Parse(w.Header().Get("Location"))
	if got := location.Query().Get("login_domain"); got != ssoTestDomain {
		t.Fatalf("login_domain is %q", got)
	}
}

// The state token is given to anyone who opens a protected page, before they log in.
func TestStateTokenCannotBeUsedToLogIn(t *testing.T) {
	a := ssoTestAuthenticator()
	w := authorizeRedirect(t, a, "https://"+ssoTestDomain+"/")
	location, _ := url.Parse(w.Header().Get("Location"))
	state := location.Query().Get("state")
	if state == "" {
		t.Fatal("expected a state token")
	}

	w = httptest.NewRecorder()
	a.RequireAuth(w, httptest.NewRequest(http.MethodGet,
		"https://"+ssoTestDomain+"/?sso_token="+url.QueryEscape(state), nil), Tunnel{Domain: ssoTestDomain})
	if len(w.Result().Cookies()) != 0 {
		t.Fatal("a state token must never start a session")
	}
}

func TestRelayTokenStartsASessionOnce(t *testing.T) {
	a := ssoTestAuthenticator()
	a.sessions.add("new", ssoSessionRecord{Domain: ssoTestDomain, LoginAt: time.Now().Unix()}, a.sessionOver)
	relay := a.signToken(purposeRelay, ssoRelayClaims{SessionId: "new", Domain: ssoTestDomain, Exp: time.Now().Add(time.Minute).Unix()})
	for _, want := range []int{1, 0} {
		w := httptest.NewRecorder()
		a.RequireAuth(w, httptest.NewRequest(http.MethodGet,
			"https://"+ssoTestDomain+"/?sso_token="+url.QueryEscape(relay), nil), Tunnel{Domain: ssoTestDomain})
		if got := len(w.Result().Cookies()); got != want {
			t.Fatalf("%d cookies, want %d", got, want)
		}
	}
}

func TestOnlySessionTokensWorkAsCookies(t *testing.T) {
	a := ssoTestAuthenticator()
	for _, purpose := range []tokenPurpose{purposeRelay, purposeState} {
		if _, ok := a.validSessionCookie(sessionRequest(a, purpose, 0, 0), ssoTestDomain); ok {
			t.Errorf("a %s token must not be accepted as a session cookie", purpose)
		}
	}
}

func TestReturnToMustMatchTheDomain(t *testing.T) {
	a := ssoTestAuthenticator()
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
