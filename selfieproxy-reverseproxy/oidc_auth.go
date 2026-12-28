package boringproxy

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync/atomic"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
)

const (
	ssoSessionCookieName = "_selfieproxy_sso"
	ssoRelayTokenTTL     = 60 * time.Second
	ssoStateTTL          = 10 * time.Minute
	ssoSigningKeyFile    = "selfieproxy_sso_signing_key"
	ssoClientId          = "selfieproxy"
	ssoDiscoveryTimeout  = 5 * time.Second
	ssoDiscoveryMinWait  = 250 * time.Millisecond
	ssoDiscoveryMaxWait  = 3 * time.Second
)

// tokenPurpose is mixed into every signature, so a token of one kind never verifies as
// another. This is load-bearing: the state token is handed to visitors who haven't logged
// in, and its fields are a superset of the relay token's -- without this it could be replayed
// as ?sso_token= to obtain a session without logging in at all.
type tokenPurpose string

const (
	purposeSession tokenPurpose = "session"
	purposeRelay   tokenPurpose = "relay"
	purposeState   tokenPurpose = "state"
)

// oidcAuthHolder is populated asynchronously by StartOidcAuth -- see its
// doc comment for why OIDC discovery can't happen synchronously during
// Listen()'s startup. Every call site treats a nil Load() as "single sign
// on isn't ready yet" rather than "single sign on is disabled" (that's
// -sso-domain == "").
var oidcAuthHolder atomic.Pointer[OidcAuthenticator]

// OidcAuthenticator is boringproxy's embedded OIDC Relying Party: one
// instance, built once discovery against selfieproxy-identity-provider succeeds,
// shared across every "server"-termination tunnel request and the portal
// domain. RequireAuth is the single check called from the dispatch path.
// idleTTL/maxTTL come from -sso-idle-minutes/-sso-max-minutes (defaults 30
// and 600 minutes, matching Keycloak's own SSO Session Idle/Max defaults)
// and apply to every domain alike.
type OidcAuthenticator struct {
	verifier *oidc.IDTokenVerifier
	// accessTokenVerifier checks everything but the audience, see validAccessToken.
	accessTokenVerifier *oidc.IDTokenVerifier
	oauth2Config        oauth2.Config
	adminDomain         string
	portalDomain        string
	consoleDomain       string
	signingKey          []byte
	idleTTL             time.Duration
	maxTTL              time.Duration
	sessions            *ssoSessionStore
}

// ssoSessionClaims is the session cookie. It records when things happened rather than when
// they expire, so the limits in force right now are applied on every request: changing a
// limit affects sessions that already exist, in both directions. SessionId points at the
// ssoSessionRecord, without which the cookie is worthless.
type ssoSessionClaims struct {
	SessionId string `json:"sid"`
	Domain    string `json:"domain"`
	LoginAt   int64  `json:"login_at"`
	LastSeen  int64  `json:"last_seen"`
}

// ssoRelayClaims is the single-hop ?sso_token= that carries a completed login from the admin
// domain's callback back to the domain the user was visiting.
type ssoRelayClaims struct {
	SessionId string `json:"sid"`
	Domain    string `json:"domain"`
	Exp       int64  `json:"exp"`
}

// ssoStateClaims is the "state" param round-tripped through the IdP. It
// carries the PKCE code_verifier itself, since there is deliberately no
// server-side session store to stash it in between /oidc/authorize and
// /oidc/callback.
type ssoStateClaims struct {
	Domain   string `json:"domain"`
	ReturnTo string `json:"return_to"`
	Verifier string `json:"verifier"`
	Exp      int64  `json:"exp"`
}

// StartOidcAuth kicks off asynchronous OIDC discovery against ssoDomain and
// returns immediately; it never blocks Listen()'s startup. This matters
// because of a bootstrap ordering problem: discovery is an HTTP call to
// the single sign on server, which boringproxy itself proxies to via -sso-domain --
// so it can only succeed once boringproxy's own accept loop is running.
// selfieproxy-sso-server boots concurrently with boringproxy (no
// depends_on between them in docker-compose.yaml, precisely so it
// isn't serialized behind boringproxy's healthcheck), but if discovery
// happened synchronously before Listen() starts, the two would still
// deadlock waiting on each other. Discovery is retried with a short
// backoff in the background instead, and every dispatch-path caller
// (RequireAuth's callers in boringproxy.go, HandleAuthorize,
// HandleCallback) treats a not-yet-ready OidcAuthenticator as a transient
// 503, not a hard failure.
// A blank ssoDomain disables single sign on entirely -- never the case in the
// Selfie Proxy deployment, but kept as an escape hatch for anyone running the
// bare boringproxy binary directly.
func StartOidcAuth(ssoDomain, adminDomain, portalDomain, consoleDomain string, idleTTL, maxTTL time.Duration) {
	if ssoDomain == "" {
		log.Println("Single sign on disabled (-sso-domain not set)")
		return
	}
	issuer := "https://" + ssoDomain

	signingKey, err := loadOrCreateSsoSigningKey()
	if err != nil {
		log.Fatal("failed to initialize single sign on signing key: ", err)
	}

	sessions := loadSsoSessionStore(filepath.Join(DBFolderPath, ssoSessionsFile))

	go func() {
		backoff := ssoDiscoveryMinWait
		for {
			ctx, cancel := context.WithTimeout(context.Background(), ssoDiscoveryTimeout)
			provider, err := oidc.NewProvider(ctx, issuer)
			cancel()

			if err == nil {
				oidcAuthHolder.Store(&OidcAuthenticator{
					verifier:            provider.Verifier(&oidc.Config{ClientID: ssoClientId}),
					accessTokenVerifier: provider.Verifier(&oidc.Config{SkipClientIDCheck: true}),
					oauth2Config: oauth2.Config{
						ClientID:    ssoClientId,
						Endpoint:    provider.Endpoint(),
						RedirectURL: fmt.Sprintf("https://%s/oidc/callback", adminDomain),
						Scopes:      []string{oidc.ScopeOpenID, "profile", "email"},
					},
					adminDomain:   adminDomain,
					portalDomain:  portalDomain,
					consoleDomain: consoleDomain,
					signingKey:    signingKey,
					idleTTL:       idleTTL,
					maxTTL:        maxTTL,
					sessions:      sessions,
				})
				log.Printf("OIDC single sign on ready (issuer %s)\n", issuer)
				return
			}

			log.Printf("OIDC discovery against %s failed, retrying in %s: %s\n", issuer, backoff, err)
			time.Sleep(backoff)
			if backoff < ssoDiscoveryMaxWait {
				backoff *= 2
			}
		}
	}()
}

func loadOrCreateSsoSigningKey() ([]byte, error) {
	path := filepath.Join(DBFolderPath, ssoSigningKeyFile)

	existing, err := os.ReadFile(path)
	if err == nil && len(existing) > 0 {
		return existing, nil
	}
	if err != nil && !os.IsNotExist(err) {
		return nil, fmt.Errorf("failed reading %s: %w", path, err)
	}

	key := make([]byte, 32)
	if _, err := rand.Read(key); err != nil {
		return nil, fmt.Errorf("failed generating single sign on signing key: %w", err)
	}
	if err := os.WriteFile(path, key, 0600); err != nil {
		return nil, fmt.Errorf("failed writing %s: %w", path, err)
	}

	return key, nil
}

// requireSsoIfNeeded is the dispatch-path entry point: called for every
// "server"-termination tunnel (tunnel.SsoProtected gates it) and, always,
// for the portal-domain synthetic tunnel. Returns true if the request may
// proceed to proxyRequest as-is; false if it already wrote a response
// (redirect or an error) and the caller must return immediately.
func requireSsoIfNeeded(w http.ResponseWriter, r *http.Request, tunnel Tunnel, protected bool) bool {
	if !protected {
		return true
	}

	oidcAuth := oidcAuthHolder.Load()
	if oidcAuth == nil {
		w.WriteHeader(http.StatusServiceUnavailable)
		fmt.Fprint(w, "Selfie Proxy is starting... please retry shortly")
		return false
	}

	return oidcAuth.RequireAuth(w, r, tunnel)
}

// RequireAuth is the single sign on check: a valid session cookie for this
// exact domain proceeds and has its last-seen time refreshed (never its login
// time, so activity can't extend the absolute limit), unless the regular check with the IdP
// finds that the login has ended; a valid relay token
// (?sso_token=) for this domain starts a new session and strips the token from
// the URL; anything else starts a fresh authorization round trip via the admin
// domain. A user who is logged in but may not use the tunnel (mayUse) gets an
// error page and keeps the session: sending them to the IdP would only bring them
// straight back here. The IdP shows the login page of the authentication exception that
// applies (Tunnel.matchedException), if any.
//
// A tunnel with an OidcClient also lets in a JWT for that client, since an API client can't log
// in here. For the same reason anything but a page being opened gets a 401 instead of the
// redirect, and a CORS preflight, which browsers always send without a login, is let through.
func (a *OidcAuthenticator) RequireAuth(w http.ResponseWriter, r *http.Request, tunnel Tunnel) bool {
	domain := tunnel.Domain
	if tunnel.OidcClient != "" && isCorsPreflight(r) {
		return true
	}

	loggedIn := false
	if claims, ok := a.validSessionCookie(r, domain); ok && a.stillLoggedIn(claims.SessionId, ssoRecheckInterval) {
		// Read after the check, which may just have updated the user's groups.
		session, exists := a.sessions.get(claims.SessionId)
		if exists && tunnel.OidcClient != "" && !session.Identity.mayUse(tunnel) {
			// The client may be newer than what is known about the user.
			exists = a.stillLoggedIn(claims.SessionId, ssoRecheckBeforeRefusal)
			if exists {
				session, exists = a.sessions.get(claims.SessionId)
			}
		}
		if exists && session.Identity.mayUse(tunnel) {
			a.setSessionCookie(w, claims.SessionId, domain, claims.LoginAt)
			return true
		}
		loggedIn = exists
	}

	if tunnel.OidcClient != "" && a.validAccessToken(r, tunnel.OidcClient) {
		return true
	}
	if loggedIn {
		writeNoAccess(w, domain)
		return false
	}

	if ssoToken := r.URL.Query().Get("sso_token"); ssoToken != "" {
		var claims ssoRelayClaims
		if payload, ok := a.verifyToken(purposeRelay, ssoToken); ok && json.Unmarshal(payload, &claims) == nil &&
			claims.Domain == domain && time.Now().Unix() <= claims.Exp {

			if session, ok := a.sessions.start(claims.SessionId, domain); ok {
				a.setSessionCookie(w, claims.SessionId, domain, session.LoginAt)

				q := r.URL.Query()
				q.Del("sso_token")
				redirectUrl := r.URL.Path
				if encoded := q.Encode(); encoded != "" {
					redirectUrl += "?" + encoded
				}
				http.Redirect(w, r, redirectUrl, http.StatusFound)
				return false
			}
		}
	}

	if tunnel.OidcClient != "" && !opensPage(r) {
		challenge := "Bearer"
		if bearerToken(r) != "" {
			challenge = `Bearer error="invalid_token"`
		}
		w.Header().Set("WWW-Authenticate", challenge)
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(http.StatusUnauthorized)
		return false
	}

	returnUrl := *r.URL
	if q := returnUrl.Query(); q.Has("sso_token") {
		q.Del("sso_token")
		returnUrl.RawQuery = q.Encode()
	}
	returnTo := fmt.Sprintf("https://%s%s", r.Host, returnUrl.RequestURI())
	authorizeUrl := fmt.Sprintf("https://%s/oidc/authorize?domain=%s&return_to=%s",
		a.adminDomain, url.QueryEscape(domain), url.QueryEscape(returnTo))
	if tunnel.matchedException != "" {
		authorizeUrl += "&exception=" + url.QueryEscape(tunnel.matchedException)
	}
	http.Redirect(w, r, authorizeUrl, http.StatusFound)
	return false
}

func isCorsPreflight(r *http.Request) bool {
	return r.Method == http.MethodOptions && r.Header.Get("Origin") != "" && r.Header.Get("Access-Control-Request-Method") != ""
}

// opensPage tells whether a browser is opening a page, and so can show a login page. Browsers
// that don't send Sec-Fetch-Mode still ask for HTML.
func opensPage(r *http.Request) bool {
	if mode := r.Header.Get("Sec-Fetch-Mode"); mode != "" {
		return mode == "navigate"
	}
	return bearerToken(r) == "" && strings.Contains(r.Header.Get("Accept"), "text/html")
}

func bearerToken(r *http.Request) string {
	scheme, token, _ := strings.Cut(r.Header.Get("Authorization"), " ")
	if !strings.EqualFold(scheme, "Bearer") {
		return ""
	}
	return strings.TrimSpace(token)
}

// validAccessToken tells whether the request has a JWT from the IdP that is valid for an OIDC
// client. Only access tokens: an ID token has another typ. The IdP lists the clients in the
// token by the same rule as its audience.
func (a *OidcAuthenticator) validAccessToken(r *http.Request, client string) bool {
	raw := bearerToken(r)
	if raw == "" {
		return false
	}
	token, err := a.accessTokenVerifier.Verify(r.Context(), raw)
	if err != nil {
		return false
	}
	var claims struct {
		Type    string   `json:"typ"`
		Clients []string `json:"selfieproxy_clients"`
	}
	return token.Claims(&claims) == nil && claims.Type == "Bearer" && slices.Contains(claims.Clients, client)
}

// HandleAuthorize serves /oidc/authorize on the admin domain: starts a
// fresh PKCE authorization-code flow against the identity provider,
// encoding everything needed to resume (domain, return_to, the PKCE
// verifier) into the signed state param rather than server-side session
// storage.
func (a *OidcAuthenticator) HandleAuthorize(w http.ResponseWriter, r *http.Request) {
	domain := r.URL.Query().Get("domain")
	returnTo := r.URL.Query().Get("return_to")

	if domain == "" || returnTo == "" {
		http.Error(w, "missing domain or return_to", http.StatusBadRequest)
		return
	}

	// The relay token is appended to return_to, so it must only ever go back to the domain
	// it is valid for -- anywhere else and a link could hand a logged-in user's session to
	// another site.
	returnUrl, err := url.Parse(returnTo)
	if err != nil || returnUrl.Scheme != "https" || !strings.EqualFold(returnUrl.Hostname(), domain) {
		http.Error(w, "return_to does not match domain", http.StatusBadRequest)
		return
	}

	verifier := oauth2.GenerateVerifier()
	options := []oauth2.AuthCodeOption{
		oauth2.S256ChallengeOption(verifier),
		// Decides which login page and name are shown, the admin chooses both per server.
		oauth2.SetAuthURLParam("login_domain", domain),
	}
	if exception := r.URL.Query().Get("exception"); exception != "" {
		options = append(options, oauth2.SetAuthURLParam("login_exception", exception))
	}

	state := a.signToken(purposeState, ssoStateClaims{
		Domain:   domain,
		ReturnTo: returnTo,
		Verifier: verifier,
		Exp:      time.Now().Add(ssoStateTTL).Unix(),
	})

	authUrl := a.oauth2Config.AuthCodeURL(state, options...)
	http.Redirect(w, r, authUrl, http.StatusFound)
}

// HandleCallback serves /oidc/callback on the admin domain: completes the
// authorization-code + PKCE exchange, verifies the ID token, then bounces
// the browser back to the original domain with a short-lived relay token
// (?sso_token=) -- necessary because the session cookie set next is scoped
// to that original domain, not the admin domain this callback runs on.
func (a *OidcAuthenticator) HandleCallback(w http.ResponseWriter, r *http.Request) {
	if errParam := r.URL.Query().Get("error"); errParam != "" {
		http.Error(w, "Single sign on login failed: "+errParam, http.StatusBadRequest)
		return
	}

	code := r.URL.Query().Get("code")
	state := r.URL.Query().Get("state")

	payload, ok := a.verifyToken(purposeState, state)
	if !ok {
		http.Error(w, "invalid or tampered single sign on state", http.StatusBadRequest)
		return
	}

	var claims ssoStateClaims
	if err := json.Unmarshal(payload, &claims); err != nil || time.Now().Unix() > claims.Exp {
		http.Error(w, "expired or malformed single sign on state", http.StatusBadRequest)
		return
	}

	token, err := a.oauth2Config.Exchange(r.Context(), code, oauth2.VerifierOption(claims.Verifier))
	if err != nil {
		http.Error(w, "OIDC token exchange failed: "+err.Error(), http.StatusBadGateway)
		return
	}

	rawIdToken, ok := token.Extra("id_token").(string)
	if !ok {
		http.Error(w, "IdP token response missing id_token", http.StatusBadGateway)
		return
	}

	idToken, err := a.verifier.Verify(r.Context(), rawIdToken)
	if err != nil {
		http.Error(w, "id_token verification failed: "+err.Error(), http.StatusForbidden)
		return
	}

	var identity ssoIdentityClaims
	if err := idToken.Claims(&identity); err != nil {
		http.Error(w, "failed to parse id_token claims: "+err.Error(), http.StatusForbidden)
		return
	}

	// The is_admin claim gates the portal and console domains. The console domain
	// (selfieproxy-remote-console) gets the same treatment as the portal domain since
	// the browser SSH/RDP/VNC console it serves is Homelab-management tooling, not
	// something a login-only User should ever reach.
	if !a.mayEnter(claims.Domain, identity) {
		writeAdminOnly(w, claims.Domain)
		return
	}

	if token.RefreshToken == "" {
		http.Error(w, "IdP token response missing refresh_token", http.StatusBadGateway)
		return
	}

	now := time.Now().Unix()
	sessionId := rand.Text()
	a.sessions.add(sessionId, ssoSessionRecord{
		Domain:       claims.Domain,
		Subject:      idToken.Subject,
		RefreshToken: token.RefreshToken,
		LoginAt:      now,
		CheckedAt:    now,
		Identity:     &identity,
	}, a.sessionOver)

	relayToken := a.signToken(purposeRelay, ssoRelayClaims{
		SessionId: sessionId,
		Domain:    claims.Domain,
		Exp:       time.Now().Add(ssoRelayTokenTTL).Unix(),
	})

	returnUrl, err := url.Parse(claims.ReturnTo)
	if err != nil {
		http.Error(w, "invalid return_to in single sign on state", http.StatusBadRequest)
		return
	}
	q := returnUrl.Query()
	q.Set("sso_token", relayToken)
	returnUrl.RawQuery = q.Encode()

	http.Redirect(w, r, returnUrl.String(), http.StatusFound)
}

// ssoIdentityClaims are the ID token claims used here. GroupIds are the
// ids of the user's groups: the names, in the groups claim, are for other programs. Clients are
// the internal ids of the OIDC clients the user may use.
type ssoIdentityClaims struct {
	IsAdmin  bool     `json:"is_admin"`
	GroupIds []string `json:"group_ids"`
	Clients  []string `json:"selfieproxy_clients,omitempty"`
}

// mayUse tells whether the user may use a tunnel: its OIDC client if it has one, or else one of
// its groups (Tunnel.SsoGroups) decides. The admin always may.
func (identity *ssoIdentityClaims) mayUse(tunnel Tunnel) bool {
	if identity == nil {
		return false
	}
	if identity.IsAdmin {
		return true
	}
	if tunnel.OidcClient != "" {
		return slices.Contains(identity.Clients, tunnel.OidcClient)
	}
	for allowed := range strings.SplitSeq(tunnel.SsoGroups, "\n") {
		if allowed != "" && slices.Contains(identity.GroupIds, allowed) {
			return true
		}
	}
	return false
}

func writeNoAccess(w http.ResponseWriter, domain string) {
	w.Header().Set("Cache-Control", "no-store")
	writeHtmlErrorTitled(w, http.StatusForbidden, "No access", "This account does not have access to this server",
		logoutButton(domain, "Log in as someone else"))
}

// writeAdminOnly is for the portal and console domains. Without the logout button the user
// would be stuck: the IdP logs the same user straight back in.
func writeAdminOnly(w http.ResponseWriter, domain string) {
	w.Header().Set("Cache-Control", "no-store")
	writeHtmlErrorTitled(w, http.StatusForbidden, "No access", "Administrator access required",
		`<p>This account does not have access to the Selfie Proxy portal. Log out to continue as administrator.</p>`+
			logoutButton(domain, "Log out"))
}

func logoutButton(domain, label string) string {
	return `<p><a class="button" href="/oidc/logout?return_to=` + url.QueryEscape("https://"+domain+"/") + `">` + label + `</a></p>`
}

func (a *OidcAuthenticator) mayEnter(domain string, identity ssoIdentityClaims) bool {
	if domain != a.portalDomain && domain != a.consoleDomain {
		return true
	}
	return identity.IsAdmin
}

// sessionOver tells whether a stored session can be forgotten. The last activity is only in
// the cookie, but a session in use is also checked regularly.
func (a *OidcAuthenticator) sessionOver(session ssoSessionRecord) bool {
	now := time.Now()
	if !session.Started {
		return now.After(time.Unix(session.CheckedAt, 0).Add(ssoRelayTokenTTL))
	}
	if now.After(time.Unix(session.LoginAt, 0).Add(a.maxTTL)) {
		return true
	}
	return now.After(time.Unix(session.CheckedAt, 0).Add(a.idleTTL + ssoRecheckInterval + ssoRecheckGrace))
}

// stillLoggedIn asks the IdP, at most once per interval, whether the login behind a
// session still stands, by using its refresh token. Only a plain refusal (invalid_grant) ends
// the session at once. Any other failure says nothing about the user, so the session goes on
// for up to ssoRecheckGrace.
func (a *OidcAuthenticator) stillLoggedIn(sessionId string, interval time.Duration) bool {
	session, exists := a.sessions.get(sessionId)
	if !exists {
		return false
	}
	if !session.checkDue(time.Now(), interval) {
		return true
	}

	session.checking.Lock()
	defer session.checking.Unlock()
	if session, exists = a.sessions.get(sessionId); !exists {
		return false
	}
	now := time.Now()
	if !session.checkDue(now, interval) {
		return true
	}

	if now.Unix() >= session.nextAttempt {
		// Not the request's own context: a browser that gives up halfway must not lose a
		// refresh token the IdP has just replaced.
		ctx, cancel := context.WithTimeout(context.Background(), ssoRecheckTimeout)
		defer cancel()

		refreshToken, identity, err := a.refresh(ctx, session.ssoSessionRecord)
		if err == nil {
			return a.sessions.checked(sessionId, refreshToken, identity)
		}
		var refusal *oauth2.RetrieveError
		if errors.Is(err, errLoginChanged) || (errors.As(err, &refusal) && refusal.ErrorCode == "invalid_grant") {
			a.sessions.remove(sessionId)
			return false
		}
		log.Printf("Could not check a session for %s with the identity provider: %s\n", session.Domain, err)
		a.sessions.checkFailed(sessionId)
	}

	return now.Before(time.Unix(session.CheckedAt, 0).Add(ssoRecheckInterval + ssoRecheckGrace))
}

func (s ssoSessionRecord) checkDue(now time.Time, interval time.Duration) bool {
	return !now.Before(time.Unix(s.CheckedAt, 0).Add(interval))
}

var errLoginChanged = errors.New("the identity provider no longer vouches for this user here")

func (a *OidcAuthenticator) refresh(ctx context.Context, session ssoSessionRecord) (refreshToken string, identity *ssoIdentityClaims, err error) {
	token, err := a.oauth2Config.TokenSource(ctx, &oauth2.Token{RefreshToken: session.RefreshToken}).Token()
	if err != nil {
		return "", nil, err
	}

	// An IdP may leave the ID token out of a refresh.
	if rawIdToken, ok := token.Extra("id_token").(string); ok {
		idToken, err := a.verifier.Verify(ctx, rawIdToken)
		if err != nil {
			return "", nil, err
		}
		identity = &ssoIdentityClaims{}
		if err := idToken.Claims(identity); err != nil {
			return "", nil, err
		}
		if idToken.Subject != session.Subject || !a.mayEnter(session.Domain, *identity) {
			return "", nil, errLoginChanged
		}
	}

	return token.RefreshToken, identity, nil
}

// HandleLogout serves /oidc/logout -- a top-level carve-out checked on
// every domain (see boringproxy.go's main dispatch), not just the admin
// domain, since the single sign on cookie it clears is host-only and scoped to
// whichever domain the browser is currently on. Deliberately a free
// function rather than an OidcAuthenticator method: clearing a cookie
// needs no IdP round trip (and the session record behind it is also ended by the IdP's own
// logout, at the next check), so logout must keep working even before OIDC
// discovery completes (unlike HandleAuthorize/HandleCallback, which are
// only reachable once oidcAuthHolder is populated).
// Redirects to the IdP's /logged-out landing page so the user gets a clear
// confirmation rather than being silently bounced into a fresh login.
func HandleLogout(w http.ResponseWriter, r *http.Request, ssoDomain string) {
	if a := oidcAuthHolder.Load(); a != nil {
		a.endSession(r)
	}

	http.SetCookie(w, &http.Cookie{
		Name:     ssoSessionCookieName,
		Value:    "",
		Path:     "/",
		HttpOnly: true,
		Secure:   true,
		SameSite: http.SameSiteLaxMode,
		MaxAge:   -1,
	})

	returnTo := r.URL.Query().Get("return_to")
	if returnTo == "" {
		returnTo = "/"
	}

	if ssoDomain == "" {
		http.Redirect(w, r, returnTo, http.StatusFound)
		return
	}

	loggedOutUrl := fmt.Sprintf("https://%s/logged-out?return_to=%s", ssoDomain, url.QueryEscape(returnTo))
	http.Redirect(w, r, loggedOutUrl, http.StatusFound)
}

func (a *OidcAuthenticator) endSession(r *http.Request) {
	cookie, err := r.Cookie(ssoSessionCookieName)
	if err != nil {
		return
	}
	var claims ssoSessionClaims
	if payload, ok := a.verifyToken(purposeSession, cookie.Value); ok && json.Unmarshal(payload, &claims) == nil {
		a.sessions.remove(claims.SessionId)
	}
}

// setSessionCookie issues (or refreshes) the session cookie. loginAt is the session's own at
// login, or the existing claims' LoginAt unchanged when refreshing. It lasts as long as the
// browser: "Remember me" belongs to the IdP's own session, which logs the user back in.
func (a *OidcAuthenticator) setSessionCookie(w http.ResponseWriter, sessionId, domain string, loginAt int64) {
	token := a.signToken(purposeSession, ssoSessionClaims{
		SessionId: sessionId,
		Domain:    domain,
		LoginAt:   loginAt,
		LastSeen:  time.Now().Unix(),
	})
	http.SetCookie(w, &http.Cookie{
		Name:     ssoSessionCookieName,
		Value:    token,
		Path:     "/",
		HttpOnly: true,
		Secure:   true,
		SameSite: http.SameSiteLaxMode,
	})
}

// validSessionCookie also returns the parsed claims so RequireAuth can carry
// LoginAt forward unchanged. A cookie in a format used before session records
// existed has none -- a one-time re-login on rollout, not a crash.
func (a *OidcAuthenticator) validSessionCookie(r *http.Request, domain string) (ssoSessionClaims, bool) {
	cookie, err := r.Cookie(ssoSessionCookieName)
	if err != nil {
		return ssoSessionClaims{}, false
	}

	payload, ok := a.verifyToken(purposeSession, cookie.Value)
	if !ok {
		return ssoSessionClaims{}, false
	}

	var claims ssoSessionClaims
	if err := json.Unmarshal(payload, &claims); err != nil || claims.Domain != domain {
		return ssoSessionClaims{}, false
	}

	session, exists := a.sessions.get(claims.SessionId)
	if !exists || session.Domain != domain {
		return ssoSessionClaims{}, false
	}

	now := time.Now().Unix()
	if now > claims.LastSeen+int64(a.idleTTL/time.Second) || now > claims.LoginAt+int64(a.maxTTL/time.Second) {
		return ssoSessionClaims{}, false
	}

	return claims, true
}

// signToken/verifyToken implement the stateless, self-verifying token
// scheme shared by the session cookie, the relay token, and the state
// param: base64url(JSON payload) + "." + base64url(HMAC-SHA256 of the
// token's purpose and the raw JSON payload), all under one persisted signing key (loadOrCreateSsoSigningKey).
func (a *OidcAuthenticator) signToken(purpose tokenPurpose, claims any) string {
	payload, err := json.Marshal(claims)
	if err != nil {
		// Only ever the fixed struct types above -- a marshal failure here
		// would mean a programming error, not a runtime condition to
		// recover from.
		panic(err)
	}

	mac := hmac.New(sha256.New, a.signingKey)
	mac.Write([]byte(string(purpose) + "\x00"))
	mac.Write(payload)
	sig := mac.Sum(nil)

	return base64.RawURLEncoding.EncodeToString(payload) + "." + base64.RawURLEncoding.EncodeToString(sig)
}

func (a *OidcAuthenticator) verifyToken(purpose tokenPurpose, token string) ([]byte, bool) {
	dot := -1
	for i := len(token) - 1; i >= 0; i-- {
		if token[i] == '.' {
			dot = i
			break
		}
	}
	if dot < 0 {
		return nil, false
	}

	payload, err := base64.RawURLEncoding.DecodeString(token[:dot])
	if err != nil {
		return nil, false
	}
	sig, err := base64.RawURLEncoding.DecodeString(token[dot+1:])
	if err != nil {
		return nil, false
	}

	mac := hmac.New(sha256.New, a.signingKey)
	mac.Write([]byte(string(purpose) + "\x00"))
	mac.Write(payload)
	if !hmac.Equal(sig, mac.Sum(nil)) {
		return nil, false
	}

	return payload, true
}
