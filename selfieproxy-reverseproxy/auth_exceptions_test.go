package boringproxy

import (
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

func exceptions(t *testing.T, list ...authException) string {
	t.Helper()
	encoded, err := json.Marshal(list)
	if err != nil {
		t.Fatal(err)
	}
	return string(encoded)
}

func parsePath(t *testing.T, rawPath string) *url.URL {
	t.Helper()
	u, err := url.ParseRequestURI(rawPath)
	if err != nil {
		t.Fatal(err)
	}
	return u
}

var (
	openTo   = func(p string) authException { return authException{Path: p, Method: "none"} }
	basicFor = func(p string) authException { return authException{Path: p, Method: "basic", Username: "u", Password: p} }
	tokenFor = func(p string) authException { return authException{Path: p, Method: "token", TokenValue: p} }
	ssoFor   = func(p string) authException { return authException{Path: p, Method: "sso", SsoGroups: "g"} }
)

func TestExceptionReplacesTheWholeGate(t *testing.T) {
	bases := map[string]Tunnel{
		"open":  {},
		"sso":   {SsoProtected: true, SsoGroups: "base"},
		"basic": {AuthUsername: "base", AuthPassword: "base"},
		"token": {AuthTokenHeader: "X-Base", AuthTokenValue: "base"},
	}
	for name, base := range bases {
		base.AuthExceptions = exceptions(t, openTo("/open/*"), basicFor("/basic/*"), tokenFor("/token/*"), ssoFor("/sso/*"))
		for path, want := range map[string]Tunnel{
			"/open/x":  {},
			"/basic/x": {AuthUsername: "u", AuthPassword: "/basic/*"},
			"/token/x": {AuthTokenValue: "/token/*"},
			"/sso/x":   {SsoProtected: true, SsoGroups: "g"},
			"/other":   base,
		} {
			got, err := tunnelForPath(base, parsePath(t, path))
			got.AuthExceptions, want.AuthExceptions = "", ""
			got.matchedException = ""
			if err != nil || got != want {
				t.Errorf("%s %s: got %+v, %v, want %+v", name, path, got, err, want)
			}
		}
	}
}

func TestExceptionPatterns(t *testing.T) {
	cases := []struct {
		pattern   string
		path      string
		open      bool // matched by an exception without a gate
		protected bool // matched by one with a gate
	}{
		{"/login*.*", "/login.html", true, true},
		{"/login*.*", "/login", false, false},
		{"/health", "/health", true, true},
		{"/health", "/healthz", false, false},
		{"/health", "/health/", false, true},
		{"/health", "/Health", false, true},
		{"/docs/", "/docs/", true, true},
		{"/docs/", "/docs", false, true},
		{"/ext/*", "/ext", true, true},
		{"/ext/*", "/ext/", true, true},
		{"/ext/*", "//ext/a", true, true},
		{"/ext/*", "/ext/api/widget/123.js", true, true},
		{"/ext/*", "/EXT/a", false, true},
		{"/ext/*", "/extra/page", false, false},
		{"/ext/*", "/", false, false},
		{"/api/*/docs/*", "/api/v1/docs/a/b.html", true, true},
		{"/api/*/docs/*", "/api/v1/v2/docs/a", false, false},
		{"/assets/*.css", "/assets/css/site.css", false, false},
		{"/café/*", "/caf%C3%A9/x", true, true},
	}
	for _, tc := range cases {
		for _, e := range []authException{openTo(tc.pattern), tokenFor(tc.pattern)} {
			want := tc.open
			if e.Method != "none" {
				want = tc.protected
			}
			got, err := tunnelForPath(Tunnel{AuthExceptions: exceptions(t, e)}, parsePath(t, tc.path))
			if err != nil || (got.matchedException != "") != want {
				t.Errorf("%+v on %q: matched %q, %v, want %v", e, tc.path, got.matchedException, err, want)
			}
		}
	}
}

func TestMostSpecificExceptionWins(t *testing.T) {
	list := []authException{tokenFor("/api/*"), openTo("/api/public/*"), basicFor("/api/public/secret"), ssoFor("/api*")}
	reversed := []authException{list[3], list[2], list[1], list[0]}
	for _, order := range [][]authException{list, reversed} {
		tunnel := Tunnel{AuthExceptions: exceptions(t, order...)}
		for path, want := range map[string]string{
			"/api/x":             "/api/*",
			"/api/public/x":      "/api/public/*",
			"/API/public/x":      "/api/*",
			"/api/public/secret": "/api/public/secret",
			"/apis":              "/api*",
		} {
			got, err := tunnelForPath(tunnel, parsePath(t, path))
			if err != nil || got.matchedException != want {
				t.Errorf("%s: got %q, %v, want %q", path, got.matchedException, err, want)
			}
		}
	}
}

// The server behind the tunnel may read these paths as /admin, or the other way round.
func TestPathWithAnotherGateWhenReadDifferentlyIsRefused(t *testing.T) {
	for _, tunnel := range []Tunnel{
		{AuthExceptions: exceptions(t, basicFor("/admin/*"))},
		{SsoProtected: true, AuthExceptions: exceptions(t, openTo("/public/*"))},
	} {
		for _, path := range []string{
			"/public/../admin/x", "/public/%2e%2e/admin/x", "/admin/../public/x", "/public/..%2Fadmin/x",
			"/admin%2Fx/../../public/x", `/public/..%5Cadmin/x`, "/public/..;/admin/x",
		} {
			if got, err := tunnelForPath(tunnel, parsePath(t, path)); !errors.Is(err, errAmbiguousPath) {
				t.Errorf("%s: got %+v, %v", path, got, err)
			}
		}
		for _, path := range []string{"/other/a%2Fb", "/public/a%2Fb", "/admin/a%2Fb", "/admin/a;b=c", "/public/x;y", "/a/../b", `/other/a%5Cb`} {
			if _, err := tunnelForPath(tunnel, parsePath(t, path)); err != nil {
				t.Errorf("%s is refused", path)
			}
		}
	}

	if _, err := tunnelForPath(Tunnel{AuthExceptions: exceptions(t, basicFor("/admin/*"))}, parsePath(t, "/admin%2Fx")); err == nil {
		t.Error("/admin%2Fx is let through")
	}
	got, err := tunnelForPath(Tunnel{AuthExceptions: exceptions(t, basicFor("/admin/*"))}, parsePath(t, "/admin;a=b/x"))
	if err == nil {
		t.Errorf("/admin;a=b/x is let through: %+v", got)
	}
}

func TestInvalidExceptionsAreRefused(t *testing.T) {
	for _, invalid := range []string{
		"{", `{"path": "/x"}`, `[{"path": "/x"}]`, `[{"path": "/x", "method": "BASIC"}]`,
		`[{"path": "", "method": "none"}]`, `[{"path": "x", "method": "none"}]`,
		`[{"path": "/x", "method": "basic", "username": "u"}]`, `[{"path": "/x", "method": "basic", "password": "p"}]`,
		`[{"path": "/x", "method": "token", "token_header": "X-Key"}]`,
	} {
		_, err := tunnelForPath(Tunnel{AuthExceptions: invalid}, parsePath(t, "/"))
		if err == nil {
			t.Fatalf("%s is accepted", invalid)
		}
		w := httptest.NewRecorder()
		writeTunnelForPathError(w, err)
		if w.Code != http.StatusInternalServerError {
			t.Errorf("status %d", w.Code)
		}
	}
}

func TestExceptionCredentialsAreCheckedAndRemoved(t *testing.T) {
	tunnel, err := tunnelForPath(Tunnel{AuthTokenValue: "base",
		AuthExceptions: exceptions(t, authException{Path: "/admin/*", Method: "basic", Username: "u", Password: "p"})}, parsePath(t, "/admin/x"))
	if err != nil {
		t.Fatal(err)
	}

	w := httptest.NewRecorder()
	if checkTunnelAuth(w, request("Authorization", "Bearer base"), tunnel) {
		t.Error("the server's own token must not open the exception")
	}
	if got := w.Header()["WWW-Authenticate"][0]; got != `Basic realm="Selfie Proxy /admin/*"` {
		t.Errorf("WWW-Authenticate is %s", got)
	}

	r := request("", "")
	r.SetBasicAuth("u", "p")
	if !checkTunnelAuth(httptest.NewRecorder(), r, tunnel) || r.Header.Get("Authorization") != "" {
		t.Error("the right password must be let through, and removed")
	}
}

func TestWebsocketNeedsTheExceptionsCredentials(t *testing.T) {
	tunnel, _ := tunnelForPath(Tunnel{AuthExceptions: exceptions(t, tokenFor("/ws"))}, parsePath(t, "/ws"))
	r := request("Upgrade", "websocket")
	r.Header.Set("Connection", "Upgrade")
	w := httptest.NewRecorder()
	proxyRequest(w, r, tunnel, http.DefaultClient, "127.0.0.1", 1, upstreamErrorDefault)
	if w.Code != http.StatusUnauthorized {
		t.Errorf("status %d", w.Code)
	}
}

func TestIdentityProviderIsToldWhichExceptionIsOpened(t *testing.T) {
	a := ssoTestAuthenticator()
	w := httptest.NewRecorder()
	a.RequireAuth(w, httptest.NewRequest(http.MethodGet, "https://"+ssoTestDomain+"/a&b/x", nil), Tunnel{Domain: ssoTestDomain, matchedException: "/a&b/*"})
	location := w.Header().Get("Location")
	if !strings.Contains(location, "exception=%2Fa%26b%2F%2A") {
		t.Fatalf("location is %s", location)
	}
	w = httptest.NewRecorder()
	a.HandleAuthorize(w, httptest.NewRequest(http.MethodGet, location, nil))
	next, _ := url.Parse(w.Header().Get("Location"))
	if got := next.Query().Get("login_exception"); got != "/a&b/*" {
		t.Fatalf("login_exception is %q", got)
	}
}
