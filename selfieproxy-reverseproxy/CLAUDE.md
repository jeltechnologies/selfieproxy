# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

boringproxy is a reverse tunnel / reverse proxy manager written in Go. A single binary runs in two roles:

- **server**: runs on a machine with a public IP, terminates HTTP/HTTPS/TLS-SNI on ports 80/443, manages an embedded web UI + JSON API, and issues short-lived SSH keypairs so agents can open reverse tunnels (via the local `sshd`, using `ssh.Listen` on the agent side). boringproxy never runs its own SSH listener -- "the local `sshd`" is the host machine's real system SSH daemon, which the server only manages `~/.ssh/authorized_keys` entries for (`tunnel_manager.go`'s `addToAuthorizedKeys`); in Selfie Proxy specifically this is possible because `selfieproxy-reverseproxy` runs `network_mode: host` and bind-mounts `/root/.ssh` from the host (see root `CLAUDE.md`). `-ssh-server-port` (default `22`, `Config.SshServerPort`) is the port value stamped onto every `Tunnel.ServerPort` an agent is told to dial (`api.go`'s tunnel-list handler, re-stamped on every poll) -- it does not configure the host's sshd itself, so changing it requires separately reconfiguring that sshd's own `Port` directive to match, or agents will fail to connect. No flag or config exists on the agent side for this -- the agent always dials whatever `ServerAddress`/`ServerPort` the server's `/api/tunnels` response carries per tunnel (`agent.go`'s `BoreTunnel`), so a value change propagates to already-running agents on their next poll with no redeploy needed there. Not currently exposed through this repo's `.env`/docker-compose.yaml directly, but see `-stealth-mode` below (`STEALTH_MODE` in root `CLAUDE.md`), which overrides the effective value to `443`.

  `-stealth-mode` (default `false`, `Config.StealthMode`) disguises the agent's SSH reverse tunnel as HTTPS on port 443 instead of dialing `-ssh-server-port` (22) directly, for agents on networks that block outbound SSH but allow 443. It forces the effective `SshServerPort` to `443` and turns on an ALPN-gated dispatch branch in `Server.handleConnection` (`boringproxy.go`) that sits ahead of the normal SNI/tunnel lookup: a connection addressed to the admin domain *and* offering the custom ALPN protocol ID `selfieproxy-ssh` (the const `stealthSshAlpn`) in its ClientHello is real-TLS-terminated (reusing `tls_proxy.go`'s `ProxyTcp`, the same machinery `server-tls` tunnels already use) and the decrypted plaintext is piped to `127.0.0.1:22` (`hostSshdPort`, hardcoded -- the real, unconfigurable host sshd port, deliberately decoupled from the public-facing 443 under stealth mode). Ordinary HTTPS traffic to the admin domain (portal/agent API calls, browser requests -- ALPN `h2`/`http/1.1`) and ACME's own `acme-tls/1` challenge traffic never carry that ALPN value, so both fall through to the existing logic completely unaffected. No new subdomain, DNS record, or cert is needed: agents already dial the admin domain for SSH (`api.go`'s `sshServerAddr := a.db.GetAdminDomain()`), and its cert is already eagerly managed by certmagic at startup. On the agent side, `BoreTunnel` (`agent.go`) wraps its dial in a real `tls.Dial` (offering only the `selfieproxy-ssh` ALPN, `InsecureSkipVerify: true`) instead of a plain `net.Dial` whenever the tunnel's `SshTls` field is set (re-stamped from `Config.StealthMode` alongside `ServerPort` on every poll, same propagation mechanism) -- `InsecureSkipVerify` is safe here because TLS is only a disguise layer to defeat DPI-based port/content filtering, not the trust boundary; the SSH handshake immediately inside it still authenticates with the tunnel's own short-lived ephemeral keypair, unchanged.
- **agent**: runs on the machine hosting the actual service being exposed, polls the server's `/api/tunnels` for its assigned tunnels, and opens an SSH reverse tunnel (`client.Listen`) for each one, then proxies HTTP/TCP through it to the local service.

The root package `boringproxy` (module `github.com/boringproxy/boringproxy`) contains all core logic; `cmd/boringproxy` is the CLI entrypoint (`main.go`) that parses subcommands and calls into the package.

## Build

Requires Go 1.26+ (bumped from 1.17 when the embedded OIDC Relying Party was added —
`github.com/coreos/go-oidc/v3` and `golang.org/x/oauth2` both need a modern toolchain; see
`Dockerfile`'s `golang:1.26-alpine` builder stage).

Selfie Proxy only ever builds this via Docker (`docker compose build`, root `CLAUDE.md`) — `Dockerfile`'s
builder stage runs the `go build` below itself; there's no wrapper script and no `go:embed`
assets left in this fork (see "Web UI" below for what used to embed `logo.png`/`templates/`,
both removed along with it).

For a manual local build outside Docker:

```bash
cd cmd/boringproxy
go build
# or with version info:
go build -ldflags "-X main.Version=$(git describe --tags)"

# allow binding to low ports (80/443) without root:
sudo setcap cap_net_bind_service=+ep boringproxy
```

Tests: `go test -vet=off ./...` (`http_proxy_test.go`, `cert_events_test.go`, `agent_backup_test.go`, `certificates_backup_test.go`) -- `-vet=off` because `go vet` already fails on pre-existing warnings in untouched code (which also blocks `go test`'s implicit vet step). No lint config.

## Running

```bash
./boringproxy server                                                    # start a server
./boringproxy agent -server example.com -secret <SECRET> -agent-name <NAME> -user <USER>
./boringproxy tuntls -server example.com                                # raw TLS tunnel over stdin/stdout, ported from anderspitman/tuntls
```

Key server flags: `-admin-domain`, `-portal-domain`/`-portal-port`, `-sso-domain`/`-sso-port`, `-oidc-issuer`/`-oidc-client-id`/`-oidc-client-secret`, `-sso-idle-minutes`/`-sso-max-minutes` (default `30`/`600`, i.e. 30 minutes idle / 10 hours absolute -- see the OIDC section below), `-db-dir`, `-cert-dir`, `-http-port`/`-https-port`, `-allow-http`, `-acme-use-staging`, `-ssh-server-port` (default `22` -- see "What this is" above for why this only changes what agents are told, not the host sshd's own listening port), `-stealth-mode` (default `false` -- see "What this is" above), `-debug` (logs every request -- timestamp, remote IP, method, host, path -- to stdout; off by default since every agent poll and portal auto-refresh would otherwise log a line).

Key agent flags: `-server`, `-secret`, `-agent-name`, `-user`, `-poll-interval-ms` (min 100ms, 0 disables polling), `-dns-server`, `-daily-backup-time` (24-hour `HH:MM` UTC; configuration copies are off when not set -- `-no-config-copies` is still accepted but ignored, so an older command line doesn't crash), `-backup-keep-daily`/`-backup-keep-weekly`/`-backup-keep-monthly` (default `7`/`26`/`6` -- about 12 months, ~38 copies, ~30 MB at 800 KB each, kept after the user considered 3 months on 2026-12-13; see "Automatic configuration copies" below), `-backup-local-websites` (flag default off, but the portal's connect snippets pass it, the user's call 2026-12-13: off, copies hold local websites' settings but not their files, which keeps them small; on adds `local_websites=true` to the download, forwarded to the portal as `localWebsites=true`). The very first copy (no copies in the folder yet) always includes the files, even without the flag.

Upstream boringproxy has a `-behind-proxy` flag on both server and agent that appends to (rather than overwrites) a downstream-supplied `X-Forwarded-For` -- this fork removes it entirely (`http_proxy.go`'s `proxyRequest`/`proxyWebsocket`, `boringproxy.go`, `agent.go`, `cmd/boringproxy/main.go`) rather than keep it default-off. Trusting a client-supplied XFF value is only safe if the previous hop is fully controlled and known to have sanitized it -- a guarantee this deployment can't make (a self-hosted reverse-tunnel engine has no fixed, trusted "upstream LB" of its own). `X-Forwarded-For` is now unconditionally set to the real, non-spoofable immediate peer IP in every proxying path (plain HTTP and websocket), same as the flag's default (and only ever used) behavior. This was investigated after a report that the agent-side half of this flag (`agent.go`'s old `behindProxy` field) was already dead code for Selfie Proxy specifically -- it only ever fired for `Tunnel.TlsTermination == "client"`, a value `selfieproxy-portal`'s `TunnelMapper` never produces (it only emits `"server"`/`"client-tls"`/`"server-tls"`/`"passthrough"`) -- but removing the flag entirely closes off the underlying footgun rather than leaving unreachable-but-present machinery that a future change could silently reactivate.

On first run with no admin domain, the server prompts interactively (or via the TakingNames.io integration) to set one; on first run with no users, it creates an `admin` user and a corresponding root token, printable via `-print-login`.

## Architecture

### Connection flow (server side, `boringproxy.go`)

A single raw `net.Listener` on the HTTPS port feeds `Server.handleConnection`, which peeks the TLS ClientHello (`sni.go`) to read the SNI hostname *without* consuming the connection, then dispatches based on the tunnel's `TlsTermination` mode looked up by SNI hostname in the DB. Ahead of that DB lookup, one more check runs first when `-stealth-mode` is on: `peekClientHello` already surfaces `tls.ClientHelloInfo.SupportedProtos` (the ClientHello's ALPN list) for free, so a connection to the admin domain offering the custom ALPN ID `selfieproxy-ssh` is diverted straight to the real host sshd (`127.0.0.1:22`) via `ProxyTcp`, before the tunnel lookup ever runs -- see "What this is" above for the full stealth-mode design.

- `client` / `passthrough` / `client-tls`: raw bytes are piped straight through to the client's tunnel port (`passthroughRequest`) — TLS is terminated by the client (or not at all).
- `server-tls`: the server terminates TLS itself and forwards decrypted TCP to the client (`tls_proxy.go`'s `ProxyTcp`).
- anything else (including admin domain / plain HTTP tunnels, and a domain with no `Tunnel` record at all — see the self-signed-cert paragraph below for how that reaches here without failing the TLS handshake first): handed to `PassthroughListener`, which feeds a normal `http.Serve` loop wired to certmagic for ACME certs, and requests are routed by `Host` header — either to the admin API/web UI, or proxied to the tunnel's local port (`http_proxy.go`'s `proxyRequest`), or, if `db.GetTunnel(hostDomain)` finds nothing at all, a 404 page (see `writeHtmlError` below) saying the domain isn't configured. Since a Server's Port Forwarding tunnels are always `passthrough` (see `TunnelMapper`) and `server-tls`-terminated tunnels are handled above without ever reaching `proxyRequest`, every ordinary tunnel this branch proxies is necessarily a Server's Web protocol (or the hidden This Server homelab's Local Websites) — which is what lets `proxyRequest`'s `upstreamErrorAgentUnreachable` mode below assume that wording unconditionally.

`proxyRequest`'s `errorMode` parameter (`upstreamErrorMode`) governs what a failed `httpClient.Do` to `address:port` reports back, since the same function serves audiences with very different needs: `upstreamErrorDefault` (the agent's own call proxying to the real homelab backend, see below) reports the raw error with a 502; `upstreamErrorStartingUp` (the portal/sso/console synthetic-tunnel calls below) reports 200 with "Selfie Proxy is starting, please retry later", since a boot-time `connection reset by peer`/`EOF` against a Java service that hasn't opened its listener yet isn't a real failure, just a race between this proxy coming up and that service finishing its own startup; `upstreamErrorAgentUnreachable` (the ordinary-tunnel call above) reports 404 with one of two small standalone HTML error pages (`writeHtmlError`, `error_page.go`), distinguished by inspecting `err` itself (`errors.As` for a `*net.OpError` with `Op == "dial"`) rather than by any state this server tracks: a dial failure means nothing is listening on `127.0.0.1:<tunnel port>` at all, i.e. the agent's own SSH reverse-tunnel bore for this server is gone (agent process down, or its SSH connection dropped) — "404 - Agent Not Found" / "the Selfie Proxy agent is disconnected" / a pointer to re-check the homelab's name/secret in the agent's `docker-compose.yaml`; anything else reaching this branch is a mid-response EOF (the dial to the tunnel port succeeded -- the agent is connected -- but it wrote no response at all, because its own dial to the real backend failed, see `tls_proxy.go`'s `handleConnection` below) — "404 - Server Not Found" / "the agent could not connect to the server in your homelab" / a pointer to check the server's "IP or hostname to homelab server" setting. Neither page ever includes the homelab's internal address/port. `error_page.go`'s `writeHtmlError`/`errorPageHead` are the single shared template (title + font-family `<style>`) behind every such page this proxy serves directly, including the no-tunnel-at-all 404 below — only the `<h1>`/body text differ per call site.

A domain with no `Tunnel` record at all used to fail the TLS handshake itself before any of this could run: `certConfig.GetCertificate` has no managed cert for it (nothing ever called `ManageSync` on it) and the old self-signed fallback only covered domains with a *pending* real cert, so `crypto/tls` sent an `internal_error` alert (`SSL_ERROR_INTERNAL_ERROR_ALERT` in Firefox, `ERR_CERT_AUTHORITY_INVALID` in Chrome) with no way to reach the HTTP layer at all. `self_signed_cert.go`'s `withSelfSignedFallback` now takes a `certFallback` decision instead of a plain pending/not-pending bool, but it still only has two outcomes: `certFallbackSelfSigned` (known tunnel with a pending real cert, *or* no tunnel at all) serves `SelfSignedCertProvider`'s per-domain cached self-signed cert; `certFallbackNone` propagates the real error. Both self-signed cases share the same cache — an earlier version tried generating a fresh, uncached cert per handshake specifically for the no-tunnel case (reasoning that the domain name there is fully visitor/attacker-controlled, via the wildcard DNS record that makes any subdomain resolve here, so caching it would let a scanner force unbounded memory growth) but that broke the actual feature: a browser's "proceed anyway" exception is keyed to the exact certificate bytes, so a new key/serial on every single connection made it re-prompt on the very next request (reload, sub-resource, anything) instead of ever sticking — confirmed live as `ERR_CERT_AUTHORITY_INVALID` persisting after clicking through. `SelfSignedCertProvider` now caches unconditionally but caps itself at `selfSignedCertCacheLimit` (1000), evicting the oldest entry (FIFO) once full — bounding the same memory-growth concern without breaking repeat visits, since legitimate use (a handful of tunnels with pending certs, plus normal traffic hitting a few misconfigured/typo'd domains) never gets close to the cap. The tradeoff that remains: the visitor still has to click through the self-signed-certificate browser warning once per domain (unavoidable — there's no legitimate cert for a domain nobody configured), but it now actually stays clicked-through, and past it they see the domain-not-configured 404 page above instead of a hard connection failure.

### Agent tunnel lifecycle (`agent.go`)

`Agent.Run` registers the agent with the server (`POST /api/agents/`), then loops: `PollTunnels` does a conditional GET against `/api/tunnels` (ETag-based, ETag is an md5 of the tunnel list, so unchanged sets short-circuit) and calls `SyncTunnels`, which diffs the new tunnel map against the current one, starting (`BoreTunnel`) any new/changed tunnels via SSH and cancelling+removing (via per-tunnel `context.CancelFunc`) any that were deleted server-side. Each `BoreTunnel` dials the server over SSH using a private key issued by the server for that tunnel, opens a remote listener, and locally proxies each accepted connection to the agent's actual service (HTTP reverse-proxying for `client` TLS termination, raw/TLS TCP proxy otherwise -- the raw/TLS path (`tls_proxy.go`'s `ProxyTcp`/`handleConnection`) sends `tunnel.Domain` as the TLS ServerName/SNI on the upstream dial, since a homelab HTTPS backend doing SNI-based vhost routing needs the public FQDN, not the tunnel's internal `ClientAddress`, which is often a bare IP or LAN-only hostname). In practice every `TunnelMapper`-produced Web Server tunnel is `server`-terminated, so it's this raw/TLS path, not the `client`-mode HTTP branch, that actually handles a homelab backend being unreachable: `handleConnection`'s dial failure just logs (e.g. `dial tcp 192.168.1.11:8006: connect: connection refused`) and closes the tunnel connection with no response written at all, which is exactly what the server's own `proxyRequest` sees as an `httpClient.Do` error (an EOF reading a response that was never sent) -- see the Connection flow section above for how that becomes a 404 rather than echoing the agent's local dial error (and the address it names) back to the browser.

### Core types (`database.go`)

`Database` is a single JSON file (`boringproxy_db.json` in `-db-dir`) guarded by one mutex, persisted synchronously on every mutation (`persist()` calls `saveJson`) — there's no transaction/locking across read-then-write API sequences (a known TODO). Top-level entities: `Tokens` (map of token string -> `TokenData{Owner, Agent}`), `Tunnels` (map of domain -> `Tunnel`), `Users` (map of username -> `User{IsAdmin, Agents}`). A `Tunnel` carries both the routing/auth config (domain, TLS termination mode, optional basic-auth, owner) and the SSH connection details for that tunnel (per-tunnel keypair, tunnel port, allowed external TCP).

### Authorization model

Every access token maps to a `TokenData{Owner, Agent}`. If `Agent` is set, the token is scoped to one agent and can only be used to poll `/api/tunnels`/`/api/agents` for that agent — not to manage tunnels/users/tokens via the web UI or general API. Otherwise the token acts as its `Owner` user, and `User.IsAdmin` gates cross-user operations (creating tunnels/tokens for other users, managing all users). This scoped-token mechanism is also how Selfie Proxy's per-agent secrets work: an agent-scoped token is minted only for an agent name already registered under a user (`Api.CreateToken` refuses otherwise), so an agent's "secret" is just its own restricted access token. This logic lives solely in `api.go` (JSON API, used by agents and directly) now — see "Web UI" below for the server-rendered UI that used to duplicate it.

### Web UI -- removed

Upstream boringproxy shipped a server-rendered admin UI (`ui_handler.go` + `templates/*.tmpl`,
`html/template` with `go:embed`, plus `logo.png`). Superseded by Selfie Proxy's own admin portal,
it was never wired up here — `boringproxy.go`'s main handler never constructed a `WebUiHandler`
and returns 403 for any admin-domain request that isn't under `/api/` or `/rest/` (both of which
stay live, since the remote agent depends on `/api/` and selfieproxy-portal's `BoringProxyClient`
depends on `/rest/`, both reached over the public admin-domain hostname). Since nothing ever
called into it, `ui_handler.go`, `templates/`, and `logo.png` were deleted outright rather than
kept as dead code -- there's no "one-line re-enable" anymore; restoring this UI would mean
pulling it back from git history.

### Portal domain (`-portal-domain`/`-portal-port`, `boringproxy.go`)

A second special-cased host, alongside the admin domain: any request whose Host matches `-portal-domain` is reverse-proxied directly to `localhost:<-portal-port>` (via the same `proxyRequest` used for ordinary tunnels, with a synthetic `Tunnel{Domain: portalDomain}` -- no Agent, no SSH bore, no DB Tunnel record). This exists specifically so Selfie Proxy's own admin portal is reachable immediately on server startup, before any agent has ever connected -- the portal itself is where you go to create the first agent and read off its secret, so it can't depend on one already existing. Cert acquisition for this domain happens the same way as the admin domain, via `certConfig.ManageSync` at startup (gated on `autoCerts`). The portal domain is now always gated behind single sign on (see below) -- the portal itself has no login left. Called with `proxyRequest`'s `upstreamErrorStartingUp` mode (see Connection flow above), same as `-sso-domain`/`-console-domain` below -- selfieproxy-portal is a separate container that can take a few seconds to finish its own Spring Boot startup after boringproxy's own listener is already up, and a `connection reset by peer` dialing `localhost:<-portal-port>` during that window is a race to retry, not a real error.

### Single sign on domain (`-sso-domain`/`-sso-port`, `boringproxy.go`)

A third special-cased host, wired identically to the portal domain (same synthetic-tunnel proxy, same eager cert acquisition): reverse-proxies to `selfieproxy-identity-provider`, the bundled OIDC Identity Provider. Never itself gated behind single sign on -- it's the IdP the gate calls out to.

### Console domain (`-console-domain`/`-console-port`, `boringproxy.go`)

A fourth special-cased host, wired identically to the portal domain (same synthetic-tunnel proxy, same eager cert acquisition, same always-gated-behind-single-sign-on treatment): reverse-proxies to `selfieproxy-remote-console`, the browser SSH/RDP/VNC console service (see root `CLAUDE.md`). Like the portal domain, `oidc_auth.go`'s `HandleCallback` rejects a login for this domain if the ID token's `is_admin` claim is present and explicitly `false` -- the browser SSH/RDP/VNC console is Homelab-management tooling, admin-only just like the portal itself, never reachable by a login-only User. Unlike the portal domain, this proxying is a genuinely thin pass-through: `selfieproxy-remote-console` runs `network_mode: host` (it must reach `AllowExternalTcp: false` tunnels at `127.0.0.1:<tunnel_port>` and the `selfieproxy-guacd` container it pairs with, neither of which a Docker bridge-network container can reach), so unlike the portal it needs no Docker bridge-network reachability from boringproxy at all -- both sides are host-networked, and the call is a plain `127.0.0.1:<-console-port>` dial like any other localhost-bound service on this host.

### Embedded OIDC Relying Party (`oidc_auth.go`)

boringproxy embeds its own OIDC client (RP), built from `-oidc-issuer`/`-oidc-client-id`/`-oidc-client-secret` (the last blank for the bundled server, a PKCE-only public client -- see `oidc_auth.go`'s doc comments for the full design). `OidcAuthenticator.RequireAuth` is the single check called from `boringproxy.go`'s main dispatch handler, gating: (1) the portal domain, always, and (2) any ordinary tunnel with `Tunnel.SsoProtected == true` -- which is only ever settable for `"server"`-termination tunnels, the only ones this server HTTP-parses (see Connection flow above). Three token kinds, all stateless/self-verifying HMAC-SHA256 (`{payload}.{sig}`, signing key persisted next to `boringproxy_db.json`): a session cookie (`_selfieproxy_sso`, scoped to the exact `Host` it was issued for), a short-lived relay token (`?sso_token=`, ~60s, used once to bounce the browser from the central `/oidc/callback` on the admin domain back to the original server's own domain before setting that domain's session cookie), and the OIDC `state` param itself (encodes `{domain, return_to, PKCE verifier}`, since there's no server-side session store between `/oidc/authorize` and `/oidc/callback`). The session cookie's lifetime defaults match Keycloak's own defaults (the de facto industry standard) but are configurable: a sliding idle deadline (`ssoClaims.Exp`, refreshed on every request that passes `RequireAuth`, `-sso-idle-minutes`, default 30) capped by an absolute maximum set once at login and never extended by activity (`ssoClaims.MaxExp`, `-sso-max-minutes`, default 600 = 10h) -- both live on `OidcAuthenticator` (`idleTTL`/`maxTTL`, set once in `StartOidcAuth` from the flags) rather than as package constants. Each protected domain (portal, and every exposed server protected with single sign on) tracks this independently, since the cookie itself is host-only and there's no cross-domain *cookie* sharing -- opening a second domain always does a fresh authorization-code round trip through `/oidc/authorize` on the admin domain and the IdP. What makes that round trip actually silent (no re-shown login form) is `selfieproxy-identity-provider`'s own login session (`IdpSessionService`, cookie `selfieproxy_idp_session`, scoped to the IdP's own host and sized by the same `-sso-idle-minutes`/`-sso-max-minutes`): `AuthorizeController.startNew` checks it before falling back to `/login`, so logging in anywhere (portal or any server) makes every other domain's next round trip silent too, symmetrically -- not just portal-first. Explicit logout (`/oidc/logout` -> `/logged-out`) also ends that IdP session, so it doesn't silently resurrect logins for domains not yet visited. A cookie signed before these fields existed unmarshals with `MaxExp == 0` and is rejected -- a one-time forced re-login on rollout, not a crash. `/oidc/authorize` and `/oidc/callback` are carve-outs on the admin domain, alongside `/api/`/`/rest/`.

Single sign on is not the only gate a tunnel can carry. `http_proxy.go`'s `checkTunnelAuth`, called at the top of `proxyRequest`, enforces two credential-based alternatives for machine clients that can't follow `RequireAuth`'s 302: HTTP Basic (`Tunnel.AuthUsername`/`AuthPassword`, `password-protect`/`username`/`password` on the API) and a static token in a header (`Tunnel.AuthTokenHeader`/`AuthTokenValue`, `token-protect`/`token-header`/`token-value`; the header defaults to `Authorization` and either the bare token or the `Bearer <token>` form is accepted). Both compare in constant time (`secureEqual`) and delete the matched header before the request is forwarded upstream, since the agent's own hop to an `http://` backend is cleartext. Deliberately no `WWW-Authenticate` on the token path: a `Basic` challenge would trigger a browser password prompt this method can't satisfy, and a bare `Bearer` challenge sends a spec-compliant MCP client into an OAuth discovery round trip a static-token gate can't complete. At most one gate is ever set -- selfieproxy-portal models this as an exclusive four-way choice (`WebAuthMethod`) -- which matters because `requireSsoIfNeeded` runs earlier, in the dispatch handler, so a tunnel carrying both would only ever honour single sign on. The portal/sso/console synthetic tunnels pass a zero-valued `Tunnel` and are exempt by construction.

Either gate can be waived for individual URLs. `Tunnel.AuthExemptPaths` (`auth-exempt-paths` on the API) holds newline-separated path patterns -- `*` matching within one path segment (`globMatch`), except that a trailing `/*` means the whole folder at any depth (`folderMatch`) -- and `authPathExempt` is consulted by both: at the top of `checkTunnelAuth` for the credential gates, and in `boringproxy.go`'s dispatch, where it is ANDed into the `SsoProtected` flag passed to `requireSsoIfNeeded`, so one list covers whichever method the Server uses. This is selfieproxy-portal's "Advanced" exceptions box under Authentication methods (`AuthExemptPaths`), whose purpose is the web program that has to serve its own login page or health check to an unauthenticated caller. Two things about it are load-bearing. The match runs against `path.Clean` of the request path, never the raw one: `r.URL.Path` arrives already percent-decoded, so `/login/%2e%2e/admin` reaches the gate as `/login/../admin`, which a `/login/*` pattern would happily match before the backend resolves the `..` and serves `/admin` to an unauthenticated caller -- cleaning first turns it into `/admin`, matching nothing. Clean also strips a trailing slash, which `authPathExempt` puts back. The trailing-`/*` folder form covers the folder itself as well (`/ext/*` matches `/ext`, `/ext/` and `/ext/api/widget/123.js`) -- otherwise a backend's own `/ext` -> `/ext/` redirect never gets past the gate (found live 2026-10-27); a `*` anywhere else still stops at a separator, so `/login*` can't reach `/login/secret`. There is deliberately no `**` (removed 2026-10-27, the user found it confusing): a run of stars in a pattern saved before then is read as one `*`, so an old `/static/**` keeps meaning the same folder. And it is a `string` rather than a `[]string` purely so `Tunnel` stays comparable: `agent.go`'s `SyncTunnels` diffs tunnels with `!=`, which a slice field would refuse to compile.

`HandleCallback` also enforces the split between Selfie Proxy's own admin and its non-admin Users
(see `selfieproxy-identity-provider`'s `UserStore`/Users pages): once the verified ID token is in
hand, a login for the portal domain specifically (`OidcAuthenticator.portalDomain`, threaded
through from `StartOidcAuth`'s `*portalDomain` argument -- not checked for any other domain
protected with single sign on) is 403'd if the token's `is_admin` claim is present and explicitly `false`, before any
relay token or session cookie is issued. An *absent* `is_admin` claim -- which is what every IdP
other than the bundled `selfieproxy-identity-provider` produces, since it's a non-standard claim --
is treated as permissive, so this whole restriction is naturally scoped to the bundled IdP without
`oidc_auth.go` needing to know which IdP is actually configured.
`/oidc/logout` is a separate carve-out checked first, on *every* domain rather than just the
admin domain (`boringproxy.go`'s dispatch, ahead of the admin/portal/sso/tunnel branching) --
since the session cookie it clears is host-only, logout has to run on whatever domain the
browser is currently on. `HandleLogout` (`oidc_auth.go`) doesn't depend on `oidcAuthHolder`
being populated, unlike authorize/callback, since clearing a cookie needs no IdP round trip; it
redirects to `/logged-out` on `-sso-domain` (the bundled IdP, always reachable regardless of
whether `-oidc-issuer` points elsewhere) for a confirmation page, then a `return_to` link back
into the server that triggered the logout.

OIDC discovery against `-oidc-issuer` runs in a background goroutine with retry/backoff (`StartOidcAuth`), never synchronously at startup -- `oidcAuthHolder` (an `atomic.Pointer[OidcAuthenticator]`) starts nil and every dispatch-path caller treats nil as "Selfieproxy is starting... please retry shortly" (503), not "single sign on disabled". This matters because boringproxy's own discovery call is an HTTP request that has to reach the single sign on server *through boringproxy's own listener* (the `-sso-domain` carve-out above) -- doing discovery synchronously before that listener starts would deadlock, since the listener can't be up yet during discovery's own call site in `main()`. `selfieproxy-identity-provider` boots concurrently with boringproxy (`docker-compose.yaml` has no `depends_on` between them -- both only wait on the `check-prerequisites` preflight), rather than waiting for boringproxy to report healthy first, so it's typically most of the way through its own (independent) Spring Boot startup by the time boringproxy's listener comes up. The retry backoff (`ssoDiscoveryMinWait`/`ssoDiscoveryMaxWait`, 250ms-3s) is deliberately short, since this is a same-host loopback call with no external rate limit to respect -- it exists only to bound the polling rate, not to protect a remote service.

### Background certificates on tunnel create (`tunnel_manager.go`)

`POST /rest/tunnels?cert=background` (the `cert-in-background` param inside `Api.CreateTunnel`,
`RequestCreateTunnel`'s `certInBackground`) creates the tunnel straight away as `CertPending`
(self-signed fallback meanwhile) instead of blocking on `manageSync`, and starts
`obtainCertInBackground`, at most 4 at a time (`backgroundCertSlots`). On success it clears
`CertPending` under the manager mutex and forgets the self-signed cert; on failure the tunnel stays
pending and `startCertRetryLoop` takes over. Only selfieproxy-portal's configuration restore uses
it; every other create still waits for the certificate. Clearing `CertPending` changes the tunnel
the agent sees, so the agent re-bores that one tunnel once -- same as after a retry-loop success.

### Certificate events (`cert_events.go`)

`newCertEventHandler` is certmagic's `OnEvent` hook, installed on `certmagic.Default` (server: `boringproxy.go`, agent: `agent.go`) *before* the first `certmagic.NewDefault()` -- background renewals run on a fresh `NewDefault()` config from the cache's `GetConfigForCert`, which copies `OnEvent` from `Default`, so setting it on `certConfig` alone would miss them. It must always return nil (a non-nil return from e.g. `cert_obtaining` aborts the operation). Two jobs:

- **ARI account-mismatch self-heal.** On a renewal failing with `unauthorized` + `'replaces'` in the detail (the stored cert was issued under a different ACME account than the current one -- see root `CLAUDE.md` on why `-acme-email` is now ignored), it deletes the `ca` field from that cert's stored metadata (`issuer_data` in `certificates/<issuer>/<domain>/<domain>.json`). certmagic only sends ARI's `replaces` when that field equals the issuer's CA (`config.go` `renewCert`), and reloads the metadata on every attempt, so the next attempt is a plain renewal under the current account; the renewed cert gets a fresh `ca`, so ARI works normally afterwards. Needed because certmagic's own fallback (skip `replaces` on retry attempt 2) is unreachable: attempt 1 tests on the staging CA, succeeds, then retries production *with* `replaces`, fails, and ends the job with `ErrNoRetry`. Not upstream-fixed as of certmagic v0.25.6. `-acme-email` was removed for the same reason. Every single-domain `ManageSync` call goes through `manageSync` instead, which retries once immediately on this error: `ManageSync` makes one attempt with no retries of its own, so otherwise the healed domain sat on its self-signed fallback until `startCertRetryLoop`'s first retry an hour later -- seen live 2026-10-26 with already-expired certs at startup.
- **Renewal-failure reporting.** Any other failed *renewal* (not first issuance -- that's `Tunnel.CertPending`'s job) is kept in memory in `CertRenewalFailures` (domain -> CA problem detail) until a later `cert_obtained` for that domain clears it. Exposed admin-only at `GET /rest/cert-renewal-failures` (`rest_api.go`, so the portal's internal token works) (also covers the fixed admin/portal/sso/console domains, which aren't tunnels); selfieproxy-portal surfaces it. In-memory only, since certmagic re-checks every managed cert shortly after startup and a still-failing renewal re-reports itself. The agent installs the same hook with nil failures (self-heal only; agent-side cert state isn't reported back to the server).

### Automatic configuration copies (`config_copies.go`, `agent_backup.go`)

Disaster recovery for the whole Selfie Proxy configuration (operator procedure: root `RESTORE.md`;
the ZIP itself is built by selfieproxy-portal, see its CLAUDE.md's "Automatic copies in homelabs").

- **Server.** `GET /api/configuration-export?recipient=age1...` accepts only an agent-scoped token
  (`agentFromToken`) and forwards to `http://127.0.0.1:<-portal-port>/internal/configuration-export`
  with `X-Selfieproxy-Internal-Token` (`Config.internalToken`, so it's now generated before
  `NewApi`), streaming the ZIP and its `X-Selfieproxy-Primary-Domain`/`X-Selfieproxy-Key-Id`
  headers back. `POST /api/configuration-export/status` (form: `status` = ok / key-replaced /
  no-volume / not-writable / error, `detail`, `saved_at`, `size_bytes`, `key_id`) is kept in memory
  per agent (`ConfigCopies`) and listed admin-only at `GET /rest/configuration-copies`. The portal
  domain carve-out 404s any path under `/internal` so the portal's internal endpoints are never
  reachable from the internet.
- **Agent.** Only with `-daily-backup-time` set (off otherwise -- the colocated `selfieproxy-localsites-agent` leaves it unset), a
  goroutine started after registration checks `/backups` (fixed, `agentBackupDir` in `main.go`)
  hourly (status report to the server): missing folder -> `no-volume`, not writable -> `not-writable` with a `chown` hint (the
  tunnels keep running either way). It loads `/backups/selfieproxy-agent.key` or creates it
  (`O_EXCL`, 0600, `#` comment lines with creation date and public key, then the
  `AGE-SECRET-KEY-1...` line) -- never overwriting an existing or invalid one. Creating it while
  copies already exist logs a loud warning, and the status is `key-replaced` for 7 days while any
  copy made with another key id remains (read from each copy's `manifest.json`
  `credentialsKeyId`, `copyKeyId`). Once a day, exactly at `-daily-backup-time` (`BackupConfig.At`; the loop sleeps until whichever of the
  hourly tick and `nextBackupTime` comes first), it downloads to a
  `.tmp` file, checks the ZIP contains `manifest.json`, and renames it to
  `backup-configuration-<domain>-<yyyy-MM-dd-HHmmss UTC>.zip` (0644; seconds keep names unique,
  an existing name is never overwritten). Older `selfieproxy-config-export-...` copies are not
  recognised at all (the user's call), so retention never touches them.
  On every agent start it makes a copy right away (`configBackup.startupCopyPending`, the user's
  call 2026-12-13); if that first copy fails (eg. network not up yet after a homelab reboot) it is
  retried on each hourly tick until one succeeds. Otherwise no catch-up: a copy time missed while the
  agent was down is skipped, and a failed daily copy isn't retried -- its `error` status keeps being
  reported until the next attempt (`configBackup.lastCopyError`). Restarting the agent several
  times a day is harmless: retention keeps only the newest copy per day. Retention keeps the
  newest per day / ISO week / month within the three keep flags, always the newest copy, and only
  ever touches files matching that name pattern. Downloads use their own `backupHttpClient` that
  verifies the server's certificate -- unlike the agent's shared `httpClient`, which sets
  `InsecureSkipVerify` (meant for self-signed homelab backends, but also used for its own
  control-plane calls).

- **Certificates** (`certificates_backup.go`). Admin-only `GET /rest/certificates` returns every
  certmagic `certificates/<issuer>/<domain>/<domain>.crt|.key|.json` file (`certmagic.Default.Storage`,
  JSON `{storageKey: base64}`); `POST` with the same shape stores the files that don't exist yet
  (never overwrites) and answers `{"imported": n}`. Keys must be exactly that 4-segment shape --
  anything else (ACME accounts, `..`) is ignored. ACME accounts are never exported: certmagic picks
  the most recently written account, so importing one would switch the account. The portal puts
  these, encrypted to the agent key, in each homelab copy and hands them back before recreating
  tunnels on restore, so `manageSync` finds them in storage instead of asking the CA.

### TakingNames.io / namedrop integration

Optional DNS automation via `github.com/takingnames/namedrop-go`: lets a user link a domain through TakingNames.io instead of manually pointing DNS at the server, handled via the `/namedrop/callback` route in `boringproxy.go`'s main handler and `Config.namedropClient`.
