package boringproxy

import (
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
)

const testIssuer = "https://idp.example.com"

var oidcServer = Tunnel{Domain: ssoTestDomain, SsoProtected: true, SsoGroups: "g", OidcClient: "photos"}

func signJwt(t *testing.T, key *rsa.PrivateKey, claims map[string]any) string {
	t.Helper()
	payload, _ := json.Marshal(claims)
	content := base64.RawURLEncoding.EncodeToString([]byte(`{"alg":"RS256","typ":"JWT"}`)) + "." + base64.RawURLEncoding.EncodeToString(payload)
	digest := sha256.Sum256([]byte(content))
	signature, err := rsa.SignPKCS1v15(rand.Reader, key, crypto.SHA256, digest[:])
	if err != nil {
		t.Fatal(err)
	}
	return content + "." + base64.RawURLEncoding.EncodeToString(signature)
}

func jwtTestAuthenticator(t *testing.T) (*OidcAuthenticator, *rsa.PrivateKey) {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	a := ssoTestAuthenticator()
	a.accessTokenVerifier = oidc.NewVerifier(testIssuer, &oidc.StaticKeySet{PublicKeys: []crypto.PublicKey{key.Public()}},
		&oidc.Config{SkipClientIDCheck: true})
	return a, key
}

func accessTokenClaims(change map[string]any) map[string]any {
	claims := map[string]any{"iss": testIssuer, "sub": "service-account-worker", "aud": []string{"worker", "photos-id"}, "typ": "Bearer",
		"exp": time.Now().Add(time.Minute).Unix(), "selfieproxy_clients": []string{"worker", "photos"}}
	for name, value := range change {
		claims[name] = value
	}
	return claims
}

func requestWithToken(token string) *http.Request {
	r := httptest.NewRequest(http.MethodGet, "https://"+ssoTestDomain+"/api", nil)
	r.Header.Set("Authorization", "Bearer "+token)
	return r
}

func TestJwtOpensAnOidcServer(t *testing.T) {
	a, key := jwtTestAuthenticator(t)
	otherKey, _ := rsa.GenerateKey(rand.Reader, 2048)
	valid := signJwt(t, key, accessTokenClaims(nil))
	tests := []struct {
		name  string
		token string
		want  bool
	}{
		{"valid", valid, true},
		{"expired", signJwt(t, key, accessTokenClaims(map[string]any{"exp": time.Now().Add(-time.Minute).Unix()})), false},
		{"other issuer", signJwt(t, key, accessTokenClaims(map[string]any{"iss": "https://evil.example.com"})), false},
		{"signed by someone else", signJwt(t, otherKey, accessTokenClaims(nil)), false},
		{"changed", valid[:len(valid)-8] + "AAAAAAAA", false},
		{"ID token", signJwt(t, key, accessTokenClaims(map[string]any{"typ": "ID"})), false},
		{"without a type", signJwt(t, key, accessTokenClaims(map[string]any{"typ": nil})), false},
		{"for another client", signJwt(t, key, accessTokenClaims(map[string]any{"selfieproxy_clients": []string{"worker"}})), false},
		{"without clients", signJwt(t, key, accessTokenClaims(map[string]any{"selfieproxy_clients": nil})), false},
		{"the admin's, without this client", signJwt(t, key, accessTokenClaims(map[string]any{"is_admin": true, "selfieproxy_clients": nil})), false},
		{"garbage", "garbage", false},
	}
	for _, tc := range tests {
		r, w := requestWithToken(tc.token), httptest.NewRecorder()
		if got := a.RequireAuth(w, r, oidcServer); got != tc.want {
			t.Errorf("%s: %v, want %v", tc.name, got, tc.want)
		}
		if tc.want && r.Header.Get("Authorization") != "Bearer "+tc.token {
			t.Errorf("%s: the server needs the token too", tc.name)
		}
		if !tc.want && (w.Code != http.StatusUnauthorized || w.Header().Get("WWW-Authenticate") != `Bearer error="invalid_token"`) {
			t.Errorf("%s: got %d %v", tc.name, w.Code, w.Header())
		}
	}
}

func TestJwtOpensNothingElse(t *testing.T) {
	a, key := jwtTestAuthenticator(t)
	token := signJwt(t, key, accessTokenClaims(map[string]any{"is_admin": true, "group_ids": []string{"g"}}))
	withException := oidcServer
	withException.AuthExceptions = `[{"path":"/api","method":"sso","sso_groups":"g"}]`
	exception, err := tunnelForPath(withException, &url.URL{Path: "/api"})
	if err != nil {
		t.Fatal(err)
	}
	for name, tunnel := range map[string]Tunnel{
		"ordinary server":                   {Domain: ssoTestDomain, SsoProtected: true, SsoGroups: "g"},
		"portal":                            {Domain: ssoTestDomain},
		"exception with a login of its own": exception,
	} {
		w := httptest.NewRecorder()
		if a.RequireAuth(w, requestWithToken(token), tunnel) || w.Code != http.StatusFound {
			t.Errorf("%s: got %d", name, w.Code)
		}
	}

	withException.AuthExceptions = `[{"path":"/api","method":"none"}]`
	if open, _ := tunnelForPath(withException, &url.URL{Path: "/api"}); open.SsoProtected || open.OidcClient != "" {
		t.Errorf("an open exception must stay open: %+v", open)
	}
}

func TestOidcServerWithoutALogin(t *testing.T) {
	a, _ := jwtTestAuthenticator(t)
	preflight := map[string]string{"Origin": "https://x.example.com", "Access-Control-Request-Method": "GET"}
	tests := []struct {
		name    string
		method  string
		headers map[string]string
		want    int // 0: passed on
	}{
		{"page", "GET", map[string]string{"Sec-Fetch-Mode": "navigate"}, http.StatusFound},
		{"page in an old browser", "GET", map[string]string{"Accept": "text/html,*/*"}, http.StatusFound},
		{"API client", "GET", nil, http.StatusUnauthorized},
		{"script in a page", "GET", map[string]string{"Sec-Fetch-Mode": "cors", "Accept": "text/html"}, http.StatusUnauthorized},
		{"websocket", "GET", map[string]string{"Sec-Fetch-Mode": "websocket"}, http.StatusUnauthorized},
		{"CORS preflight", "OPTIONS", preflight, 0},
		{"no real preflight", "GET", preflight, http.StatusUnauthorized},
		{"OPTIONS", "OPTIONS", nil, http.StatusUnauthorized},
	}
	for _, tc := range tests {
		r, w := httptest.NewRequest(tc.method, "https://"+ssoTestDomain+"/", nil), httptest.NewRecorder()
		for name, value := range tc.headers {
			r.Header.Set(name, value)
		}
		passed := a.RequireAuth(w, r, oidcServer)
		if passed != (tc.want == 0) || (!passed && w.Code != tc.want) {
			t.Errorf("%s: passed %v, status %d, want %d", tc.name, passed, w.Code, tc.want)
		}
	}
}

func TestSessionOnAnOidcServer(t *testing.T) {
	tests := []struct {
		name     string
		identity *ssoIdentityClaims
		want     bool
	}{
		{"may use the client", &ssoIdentityClaims{Clients: []string{"photos"}}, true},
		{"admin", identityOf(true), true},
		{"only in a group of the server", identityOf(false, "g"), false},
		{"other client", &ssoIdentityClaims{Clients: []string{"worker"}}, false},
	}
	for _, tc := range tests {
		a := ssoTestAuthenticator()
		w := httptest.NewRecorder()
		r := recordedSessionRequest(a, purposeSession, time.Minute, 0, ssoSessionRecord{Identity: tc.identity})
		if got := a.RequireAuth(w, r, oidcServer); got != tc.want || (!got && w.Code != http.StatusForbidden) {
			t.Errorf("%s: %v, status %d", tc.name, got, w.Code)
		}
	}
}

// Otherwise a new client would refuse everyone who is already logged in for up to 5 minutes.
func TestAccessIsAskedForAgainBeforeRefusing(t *testing.T) {
	for _, ago := range []time.Duration{time.Minute, 0} {
		a := ssoTestAuthenticator()
		idp := &fakeIdp{status: 200, body: tokens("new"),
			claims: map[string]any{"sub": "alice", "is_admin": false, "selfieproxy_clients": []string{"photos"}}}
		idp.attach(t, a)
		r := recordedSessionRequest(a, purposeSession, time.Hour, 0, ssoSessionRecord{Subject: "alice", RefreshToken: "old",
			Identity: identityOf(false), CheckedAt: time.Now().Add(-ago).Unix()})
		if got, want := a.RequireAuth(httptest.NewRecorder(), r, oidcServer), ago != 0; got != want {
			t.Errorf("last check %s ago: %v, want %v", ago, got, want)
		}
	}
}

// Several clients can share a domain, each under its own path.
func TestExceptionWithItsOwnOidcClient(t *testing.T) {
	a, key := jwtTestAuthenticator(t)
	server := oidcServer
	server.AuthExceptions = `[{"path":"/optimize/*","method":"sso","oidc_client":"optimize"}]`
	photosToken := signJwt(t, key, accessTokenClaims(nil))
	optimizeToken := signJwt(t, key, accessTokenClaims(map[string]any{"selfieproxy_clients": []string{"optimize"}}))
	for _, base := range []Tunnel{server, {Domain: ssoTestDomain, AuthExceptions: server.AuthExceptions}} {
		exception, err := tunnelForPath(base, &url.URL{Path: "/optimize/api"})
		if err != nil {
			t.Fatal(err)
		}
		if !a.RequireAuth(httptest.NewRecorder(), requestWithToken(optimizeToken), exception) {
			t.Error("the exception's own client must be accepted")
		}
		if a.RequireAuth(httptest.NewRecorder(), requestWithToken(photosToken), exception) {
			t.Error("the server's client must not open the exception")
		}
	}
	rest, _ := tunnelForPath(server, &url.URL{Path: "/"})
	if a.RequireAuth(httptest.NewRecorder(), requestWithToken(optimizeToken), rest) {
		t.Error("the exception's client must not open the server")
	}
	if _, err := parseAuthExceptions(`[{"path":"/x","method":"none","oidc_client":"optimize"}]`); err == nil {
		t.Error("an OIDC client without single sign on must be refused")
	}
}
