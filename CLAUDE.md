# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working in this repository.

## What this is

This is the **selfieproxy** project root. It does not contain application source itself —
it only orchestrates two independent subprojects via Docker Compose, plus the shared
runtime config/volumes they use:

- `selfieproxy-reverseproxy/` — a forked `github.com/boringproxy/boringproxy` reverse tunnel/proxy
  engine (Go), embedding the OIDC Relying Party too (see `oidc_auth.go`). Despite the fork
  origin, this checkout keeps it as a plain subdirectory of the root repo, not a separate git
  repository or submodule. Has its own `CLAUDE.md` with full architecture docs (connection
  flow, tunnel lifecycle, DB schema, auth model, web UI, OIDC). Read `selfieproxy-reverseproxy/CLAUDE.md`
  before working on anything under that directory.
- `selfieproxy-portal/` — the Selfie Proxy admin portal (Java/Spring), the product-facing UI
  that manages `boringproxy` tunnels/clients through its REST API. Has its own `CLAUDE.md` with
  the full product spec (login flow, homelabs, exposed servers, tunnel mapping). No login of its
  own anymore — see `selfieproxy-identity-provider/` below.
- `selfieproxy-identity-provider/` — Selfie Proxy's own bundled, OIDC Identity Provider with simplified admin/User management, also for other software (see "OIDC clients")
  (Java/Spring, same Maven/Dockerfile template as `selfieproxy-portal/`). Authenticates
  the admin portal and any exposed server with single sign on protection enabled. Self-provisions its RSA signing keypair into
  `data/selfieproxy/sso-signing-key.pem` on first boot, mirroring `ThisServerBootstrap`'s
  pattern. Reached via the same before-any-agent-exists domain carve-out as the portal (see
  `-sso-domain`/`-sso-port` in `selfieproxy-reverseproxy/CLAUDE.md`).
- `selfieproxy-localsites-webserver/` — a small self-reloading NGINX image (see its own Dockerfile/entrypoint.sh)
  that serves every Local Website (see `selfieproxy-portal/CLAUDE.md`) — one shared container, one
  `server_name` block per domain, since boringproxy always forwards a tunnel's own domain as
  the Host header end to end. Run as the `selfieproxy-local-websites` service.
- `selfieproxy-check-prerequisites/` — a tiny Alpine image (curl + bind-tools +
  `check-prerequisites.sh` baked in via its own Dockerfile) that fails fast before anything else starts if
  `PRIMARY_DOMAIN` and a `*.PRIMARY_DOMAIN` wildcard record don't already resolve to the host's public IP
  (checked as the literal DNS owner names `PRIMARY_DOMAIN` and `*.PRIMARY_DOMAIN`, covering every current and
  future subdomain — the fixed `proxylistener`/`selfieproxy`/`auth`/`console` subdomains and any exposed-server/tunnel
  subdomain created later — rather than enumerating each fixed subdomain by name). Run as the `check-prerequisites`
  service (`network_mode: host`). This check only ever covers the primary domain — any secondary domain (see `selfieproxy-portal/CLAUDE.md`'s
  "Domains" section) is registered and DNS-checked entirely at runtime through the portal's own Domains
  settings page instead, since it's added long after this container has already started.
  **Does not check port reachability** — an earlier version also verified 80/443/22 were reachable from the
  internet via `api.portscan.com` (a same-host self-dial can't be trusted for this, see git history), but that
  was removed: it produced more false positives and operational noise (flaky third-party scans, garbage public-IP
  lookups, log spam) than the port-blocking incidents it actually caught, and unlike the DNS check there was no
  way for an operator to independently and quickly re-verify a failure. If inbound 80/443 turn out to be
  firewalled, the failure now simply surfaces as boringproxy's own ACME attempts failing at startup (see the
  cert-rate-limit-resilience behavior below) rather than a dedicated pre-flight check — check the server's
  firewall/security-group rules manually if that happens (e.g. `curl https://api.portscan.com/v1/fast` and poll
  it, or any other external port scanner, from a vantage point outside the host itself — a self-dial back to the
  host's own public IP is unreliable, see above).
- `selfieproxy-remote-console/` — browser SSH/RDP/VNC console (Java/Spring, same Maven/Dockerfile
  template as `selfieproxy-portal`/`selfieproxy-identity-provider`), the CRUD for which lives in the
  admin portal as three of the four protocols a Server can have ("Terminal
  Access: SSH", "Desktop Access: RDP", "Desktop Access: VNC" -- see `selfieproxy-portal/CLAUDE.md`'s
  "Servers" section) while this service itself only serves the live browser session.
  Pairs with the `selfieproxy-guacd` service (the official,
  unmodified `guacamole/guacd` Docker image — see `THIRD-PARTY-NOTICES.md`) to bridge a WebSocket
  connection to a Homelab's SSH/RDP/VNC endpoint, reached over an `AllowExternalTcp: false` tunnel (never
  internet-reachable — see this file's "Running" section). Reached via its own always-SSO-gated,
  before-any-agent-exists domain carve-out (`-console-domain`/`-console-port`), the same shape as
  `-portal-domain`/`-sso-domain` — see `selfieproxy-reverseproxy/CLAUDE.md`.

## Layout

```
.
├── .env                          # server config, copied from .env.example
├── data/                         # runtime volumes — not committed
│   ├── reverseproxy/               # everything owned by the boringproxy engine (DB, certmagic certs, ephemeral REST token)
│   └── selfieproxy/                # Selfie Proxy's own state: servers.json (ServerStore --
│       │                            # also covers every Server's Terminal/Remote Desktop protocol, read by
│       │                            # selfieproxy-remote-console over the shared volume) + network-service-secret-key
│       │                            # (self-provisioned, see selfieproxy-portal/CLAUDE.md's "Servers"),
│       │                            # local-websites.json (LocalWebsiteStore), domains.json (DomainStore --
│       │                            # registered secondary domains only, the primary domain is never stored here),
│       │                            # selfieproxy-localsites-agent-secret,
│       │                            # default-homelab-bootstrapped (marker, see AgentBootstrap),
│       │                            # local-website-demo-bootstrapped / local-website-demo-redirect-bootstrapped
│       │                            # (markers, see LocalWebsiteDemoBootstrap -- independently tracked so
│       │                            # deleting one of the two default Local Websites doesn't recreate it),
│       │                            # sso-signing-key.pem (selfieproxy-identity-provider's self-provisioned RSA key),
│       │                            # user-groups.json (UserGroupStore -- id and name only; users.json and servers.json
│       │                            # refer to the ids),
│       │                            # login-pages.json + login-pages/ (LoginPageStore, LoginPageImageStore -- the login pages
│       │                            # the admin made and their background images, read by selfieproxy-identity-provider),
│       │                            # login-languages.json (LoginLanguageStore -- only the languages the admin added,
│       │                            # read by selfieproxy-identity-provider too),
│       │                            # connected-programs.json (ProgramStore -- see "OIDC clients"),
│       │                            # login-sessions.json (IdpSessionService -- current logins, token hashes only),
│       │                            # remote-console-settings.json (TerminalSettingsStore -- SSH console
│       │                            # font/theme settings, written by selfieproxy-remote-console's own
│       │                            # settings panel, also read/written by selfieproxy-portal for
│       │                            # configuration export/import)
│       ├── sites/                  # per-domain content roots for Local Websites — see StaticSiteProvisioner
│       └── sites-conf/             # generated NGINX server-block files, one per domain, consumed by selfieproxy-local-websites
├── selfieproxy-check-prerequisites/ # DNS pre-flight check, own Dockerfile — published as selfieproxy-check-prerequisites
├── docker-compose.yaml            # builds and runs selfieproxy-reverseproxy + selfieproxy-portal + selfieproxy-identity-provider + selfieproxy-local-websites + selfieproxy-localsites-agent + selfieproxy-remote-console + selfieproxy-guacd (depends_on selfieproxy-reverseproxy)
├── selfieproxy-reverseproxy/      # forked engine + embedded OIDC Relying Party — subdirectory of this repo, own CLAUDE.md
├── selfieproxy-portal/           # admin portal — Java/Spring, no login of its own (see selfieproxy-identity-provider)
├── selfieproxy-identity-provider/ # bundled OIDC Identity Provider with simplified admin/User management — Java/Spring, same build template as selfieproxy-portal
├── selfieproxy-remote-console/    # browser SSH/RDP/VNC console bridge — Java/Spring, same build template as selfieproxy-portal, pairs with the unmodified guacamole/guacd image
├── selfieproxy-localsites-webserver/ # self-reloading NGINX image for "Selfie Proxy hosts this" static sites
├── THIRD-PARTY-NOTICES.md         # attribution for third-party software distributed alongside this repo's own MIT-licensed code (currently: Apache Guacamole)
└── licenses/                      # full license texts referenced from THIRD-PARTY-NOTICES.md
```

## Running

Host requirement: Linux only (amd64 or 64-bit arm, e.g. a 64-bit Raspberry Pi OS on Pi 3/4/5) — `network_mode: host` rules out Docker Desktop, and only `linux/amd64`/`linux/arm64` images are published (no Windows, no 32-bit arm).

```bash
docker compose up -d --build       # selfieproxy server + admin portal
```

Every service that carries a `HEALTHCHECK` (`selfieproxy-reverseproxy`, `selfieproxy-portal`,
`selfieproxy-identity-provider`) also sets `init: true`, as does `selfieproxy-localsites-agent`
for consistency — none of the four Dockerfiles run tini/dumb-init, so each container's own
process (the Go binary or the JVM) is PID 1. Neither `exec.Command` nor any Java equivalent
exists in these codebases, but Docker's own healthcheck runner still execs a short-lived shell
into the container's PID namespace on every tick and abandons it once the check completes; that
process gets reparented to PID 1 per Linux PID-namespace semantics, and since the service itself
never calls `wait()` on children it didn't spawn, it becomes a permanent zombie. `init: true`
makes compose inject `tini` as the real PID 1 so it reaps them instead. Don't remove this
thinking it's unnecessary — without it, zombies silently accumulate at roughly one per
healthcheck interval (60s for reverseproxy, 10s for portal/identity-provider) for as long as the
container runs.

Every service in `docker-compose.yaml` carries both `image:` (a published `ghcr.io/jeltechnologies/*`
tag, built and pushed by `.github/workflows/docker-publish.yml` on every push to `main`/`v*.*.*` tag)
and `build:` (a local Dockerfile context under this repo). On a `v*.*.*` tag push, that workflow's
`release` job also creates the GitHub Release itself, once every image has finished building —
its notes are just `git log <previous-tag>..<this-tag>` (commit subject + short hash), not
PR-based, since this repo takes commits straight to `main` with no PR/branch workflow. Compose's
default `pull_policy` tries
the registry image first and only falls back to a local build if the pull fails — so a deployer
who only has `docker-compose.yaml` and `.env` (no git checkout of this repo at all) can run
`docker compose up -d` with no `--build` and no source directories present; `--build` is only
needed by someone iterating on source in this checkout (see `feedback_rebuild_after_source_edit`
in memory). This is why `selfieproxy-check-prerequisites/` has its own Dockerfile rather than
being a bare `alpine` image with the script bind-mounted in — a bind mount would require the
script file to exist on disk, defeating the self-contained deploy.

This repo only runs the server side. Agent hosts are not provisioned or run from here — the
admin portal's Agents page is the source of truth for connecting a homelab (it issues the
agent name/secret an operator needs), and guidance for running the agent process itself lives
there, not in a compose file or `.env` template in this repo.

The admin portal only runs alongside the server (it manages that server's tunnels via the
boringproxy REST API), so it's defined as a second service in `docker-compose.yaml`
rather than its own compose file, with `depends_on: selfieproxy-reverseproxy`. The
`selfieproxy-reverseproxy` container's `-portal-domain`/`-portal-port` flags (set from `SELFPROXY_ADMIN_DOMAIN`/`PRIMARY_DOMAIN` and the
selfieproxy-portal's published port, `8081`) make the portal reachable at startup by reverse-proxying
that domain directly to selfieproxy-portal, without going through any Agent/Tunnel — this is what lets
a fresh deployment reach the portal to create its first agent, before any agent exists.

`docker-compose.yaml` also runs two more services, both existing solely to power the
Local Websites feature (see `selfieproxy-portal/CLAUDE.md`): `selfieproxy-local-websites` (the `selfieproxy-localsites-webserver/`
image, a shared NGINX serving every Local Website by `server_name`) and `selfieproxy-localsites-agent`
(an ordinary boringproxy agent, colocated with the server instead of a remote network — the
"This Server" homelab, deliberately hidden from the Homelabs page and the Servers homelab
dropdown, since it's not something a user picks or manages directly). Unlike every other agent
(and unlike `selfieproxy-reverseproxy`/`selfieproxy-remote-console`/`selfieproxy-guacd` below),
`selfieproxy-localsites-agent` runs `network_mode: host` and as root, same as
`selfieproxy-reverseproxy` (pinned `USER: root`/`HOME: /root`) -- unlike a real homelab agent, it's
trusted, colocated server-side infrastructure rather than a process an operator runs on their own,
separately-administered network, so there's no reason to sandbox it any tighter than the rest of
the server. It reaches `selfieproxy-local-websites` over that shared host networking at the
host-published `127.0.0.1:8090` -- `SitesWebserverProperties`' own default
(`sites-webserver.host`/`.port` in `application.properties`), so `docker-compose.yaml` doesn't need
to override it at all. The agent role has no volume of its own at all (the old
`-cert-dir`/`this-server-certmagic` mount was removed entirely -- see `selfieproxy-portal/CLAUDE.md`'s
"Agents" section for why: the agent binary never actually writes a certificate in this product,
only the *server* role does). The `boreagent` user (uid/gid `1000`) and `su-exec` baked into the
`selfieproxy-reverseproxy` image (`Dockerfile`) exist solely for the external/homelab agent role
below, which stays root-optional-but-not-default (see `selfieproxy-portal/CLAUDE.md`'s "Agents"
section for why *that* one keeps `network_mode: host` — real local-hostname-resolution requirement,
not just habit) -- the colocated agent here doesn't use either. Unlike every other agent, `selfieproxy-localsites-agent` needs no secret
copy-pasted into `.env` — its entrypoint blocks on `data/selfieproxy/selfieproxy-localsites-agent-secret`
existing, a file `ThisServerBootstrap` (`selfieproxy-portal`) republishes on every startup, so
it self-provisions. `selfieproxy-local-websites` is deliberately the last service to start in
the stack — its `depends_on` waits on both `check-prerequisites` (`service_completed_successfully`)
and `selfieproxy-localsites-agent` (`service_started`, the last service in every other service's
dependency chain), so the shared NGINX only comes up once everything upstream of it — DNS
preflight, the OIDC IdP, boringproxy, the portal, and the colocated agent — has already started.

On first boot, `selfieproxy-portal` also auto-creates two default Local Websites through this
same `selfieproxy-local-websites` infrastructure: a demo content site at `www.PRIMARY_DOMAIN`
(bundled with the portal itself, see `selfieproxy-portal/CLAUDE.md`'s "Local websites" section)
and a redirect from the bare `PRIMARY_DOMAIN` to it — see `LocalWebsiteDemoBootstrap`, the same
one-time, marker-file-gated pattern `AgentBootstrap` already uses for the default homelab above,
applied independently to each of the two. That demo content (`selfieproxy-portal/src/main/resources/local-website-demo/`)
is also this project's own public marketing site content (screenshots, FAQ, feature tour) --
`selfieproxy-portal/pom.xml`'s `zip-local-website-demo` antrun execution bundles it into the jar at
`target/classes/local-website-demo.zip` on every Maven build so it ships inside the portal image
with no separate download step (see `selfieproxy-portal/CLAUDE.md`'s "Local websites" section). A
second, export-only Docker stage, `selfieproxy-portal/Dockerfile`'s `website-zip` (`FROM scratch`,
never part of the runtime image), makes that same zip grabbable straight onto the host, reusing
whatever's already cached from the ordinary image build with no extra Maven invocation --
**always export to a throwaway directory first, then `cp` just the one file out**, never point
`--output type=local,dest=` directly at this repo's root (or anywhere under it containing `data/`):
confirmed live that buildx's local exporter recursively walks the *entire* destination tree, not
just the path(s) it's writing, and chokes (`permission denied`) on anything unreadable it finds
there -- e.g. `data/reverseproxy/this-server-certmagic`'s uid-1000-only cert directories. Safe
two-step form, run from inside `selfieproxy-portal/`:
```
docker buildx build --target website-zip --output type=local,dest=/tmp/website-zip-export .
cp /tmp/website-zip-export/local-website-demo.zip ../local-website-demo.zip
```
landing at this repo's root as `local-website-demo.zip` (gitignored, both by the blanket `*.zip`
rule and an explicit entry). This is how content edits made here get carried over to a
separately-hosted production Selfie Proxy: download the zip from this repo root and upload it
through that server's own Local Websites edit page (see "Uploading a ZIP" in
`selfieproxy-portal/CLAUDE.md`'s "Local websites" section) -- there's no other sync mechanism
between two independent Selfie Proxy deployments. Note this only refreshes a *fresh* install's
bootstrapped demo site or the downloadable zip itself -- an already-bootstrapped `www` Local
Website on a running server (this dev server included) keeps its existing live content
untouched by a portal image rebuild, by design (see `LocalWebsiteDemoBootstrap` above); seeing
edited content live there always requires that same manual "Upload a ZIP" step, even here.

Two further services power the browser SSH/RDP/VNC console feature (a Server's Terminal and Remote
Desktop protocols in the portal, see `selfieproxy-portal/CLAUDE.md`): `selfieproxy-guacd` (the official, unmodified
`guacamole/guacd` Docker image — the one deliberate exception to every other service here
carrying both `image:` and `build:`, since there is nothing of ours to build) and
`selfieproxy-remote-console` (the WebSocket bridge between a browser and `guacd`, own
Java/Spring module, same build template as `selfieproxy-portal`). Both run `network_mode: host`,
like `selfieproxy-reverseproxy` — this is load-bearing, not just
consistency: one of these services' underlying tunnel is created with `AllowExternalTcp: false`
(see `selfieproxy-reverseproxy/CLAUDE.md`'s "Core types" section), which binds its listener to
`127.0.0.1` on the server host rather than `0.0.0.0` — deliberately never reachable from the
internet, only from a process sharing the host's own network namespace. `guacd` itself is
further restricted to bind only `127.0.0.1:4822` (`GUACD_BIND_HOST`), since it has no
authentication of its own and must never be reachable by anything but
`selfieproxy-remote-console` on this same host. The two communicate over that same loopback
interface; `selfieproxy-remote-console` reaches boringproxy's REST API only indirectly (it never
creates/deletes tunnels itself -- the portal does, same as any other Server) and reads/
decrypts credentials from `data/selfieproxy/servers.json`/`network-service-secret-key`, both
owned and self-provisioned by `selfieproxy-portal` (this service only ever reads them). The browser reaches
`selfieproxy-remote-console` through its own always-SSO-gated, admin-only domain carve-out
(`-console-domain`/`-console-port`, default subdomain `console`) — see
`selfieproxy-reverseproxy/CLAUDE.md`. See `THIRD-PARTY-NOTICES.md` for how Apache Guacamole is
consumed (unmodified Docker image, unmodified Maven dependency, unmodified vendored JS asset) --
unlike `selfieproxy-reverseproxy`, it is not forked.

The server host's `.env` (from `.env.example`) only needs `PRIMARY_DOMAIN` and
`ADMIN_PORTAL_USERNAME`/`ADMIN_PORTAL_BOOTSTRAP_PASSWORD` — now consumed by `selfieproxy-identity-provider`
(the bundled OIDC IdP), not `selfieproxy-portal`, which has no login of its own left. `PRIMARY_DOMAIN` is
fixed for the lifetime of the deployment — it's needed to reach the portal/identity-provider before
anything else exists, so it can never be changed or removed once set. Additional domains ("secondary"
domains internally, never called that in the UI) can be registered later entirely through the portal's
own Domains settings page (`selfieproxy-portal/CLAUDE.md`'s "Domains" section) — they have no `.env`
representation at all, since they're admin-managed runtime state (`data/selfieproxy/domains.json`,
`DomainStore`), not server bootstrap configuration.
`ADMIN_PORTAL_BOOTSTRAP_PASSWORD` is a one-time seed, not a live credential: `AdminUserStore`
bcrypt-hashes it into a persisted admin record (`data/selfieproxy/admin-user.json`) only on first
boot, when no record exists yet, and the first login is forced through a change-password screen
before the admin's OIDC session is issued (left blank on first boot, the identity provider refuses to start rather than create an admin without a password) — after that, the `.env` value is permanently ignored
and the real password only lives in that hashed record. Sibling to that record is
`data/selfieproxy/users.json` (`UserStore`), the list of non-admin Users — login-only identities
that can authenticate against any exposed server protected with single sign on but never the portal (see the "Users"
entry under the admin portal's Settings menu, `selfieproxy-portal/CLAUDE.md`'s Login section). No
bootstrap: the file simply doesn't exist until the admin adds the first user. Each User record
also carries `disabled` (absent = enabled) and `lastLoginAt` (the last time the password was typed;
`admin-user.json` has `lastLoginAt` too) -- see `selfieproxy-portal/CLAUDE.md`'s "Users page" for
what disabling does. A User can also have `firstName`, `lastName`, `email` and `attributes` (free
names and values). `username` is the key and the `sub` of boringproxy's token; the `id`, not shown anywhere, is the `sub` for
OIDC clients. Users log
in with either username or email. All of these end up in the ID token (`TokenMinter`),
every attribute as a top-level claim -- eg. the numeric `familie_archief_person_nr` the user's family
archive needs. The admin has none of them. boringproxy doesn't pass its token on to the server behind it; an OIDC client
gets tokens of its own.
A User can also be in any number of **user groups** (`User.groups`, ids from `data/selfieproxy/user-groups.json`,
`UserGroupStore`), which decide what servers protected with single sign on they can open: one shared group is
enough, and a server without groups is for the admin only. Administrators is built in, holds only the admin and
can't be changed or imitated. The token has `groups` (names, `["Administrators"]` for the admin) and `group_ids`
(for boringproxy). See `selfieproxy-portal/CLAUDE.md`'s "User groups". Unlike the admin
record, which is never exported, `data/selfieproxy/users.json`'s non-admin Users *are* included in a
configuration export/import (username + bcrypt hash + `disabled` + names, email, attributes and user groups, never `lastLoginAt`; a Keycloak-migrated user who hasn't logged in yet carries `legacyPasswordHash` instead of the bcrypt hash, through the IdP's `/internal/users-export`/
`/internal/users-import`, see `selfieproxy-portal/CLAUDE.md`'s "Backup and restore"). Five more
vars are optional, poweruser-only overrides with sensible defaults baked into
application.properties/docker-compose.yaml (both must agree, since they're not read from a
single source of truth): `REVERSE_PROXY_LISTENER_SUBDOMAIN` (default
`proxylistener`, the subdomain boringproxy's admin/tunnel-control plane listens on),
`SELFPROXY_ADMIN_DOMAIN` (default `selfieproxy`, the portal's own subdomain),
`SELFPROXY_AUTH_DOMAIN` (default `auth`, `selfieproxy-identity-provider`'s own subdomain),
`SELFPROXY_CONSOLE_DOMAIN` (default `console`, `selfieproxy-remote-console`'s own subdomain), and
`DEFAULT_HOMELAB` (default `my-homelab`, the name selfieproxy-portal bootstraps a default
agent under on first boot, see the Agents page). The admin's own
username/password are changed from the pinned admin row on the portal's Users page; there's no separate
self-service page for that. `DEBUG_MODE` (default `false`) turns on
boringproxy's `-debug` per-request access log (timestamp, remote IP, method, host, path) to
stdout — off by default since every agent poll and every Homelabs-page auto-refresh tick would
otherwise log a line. The same flag also gates `selfieproxy-local-websites`' NGINX access log
(`access_log off;` by default, `access_log /dev/stdout;` only when `DEBUG_MODE=true` — see its
`entrypoint.sh`, which generates `/etc/nginx/access_log.conf` from the env var at container
start), since every request to every Local Website would otherwise log a line there too. It also
gates whether `selfieproxy-portal`, `selfieproxy-identity-provider`, and `selfieproxy-remote-console`
send `Cache-Control: no-cache` for their own static JS/CSS
(`spring.web.resources.cache.cachecontrol.no-cache`, each module's own `application.properties`) —
normal browser caching (faster, the default) unless `DEBUG_MODE=true`, in which case every load
force-revalidates so a rebuilt+redeployed container never keeps serving stale JS/CSS to an
already-open tab; the portal's pages also link to their CSS/JS by a content hash
(`spring.web.resources.chain.strategy.content`), so there an update reaches every browser regardless; `selfieproxy-remote-console` has no `env_file: .env` of its own the other two
get for free, so it needs `DEBUG_MODE` passed through explicitly via `docker-compose.yaml`'s
`environment:` block instead.
`SSO_SESSION_IDLE_MINUTES`/`SSO_SESSION_MAX_MINUTES` (default `30`/
`600`, i.e. 30 minutes idle / 10 hours absolute, matching Keycloak's own SSO Session Idle/Max
defaults) become boringproxy's `-sso-idle-minutes`/`-sso-max-minutes`, governing the `_selfieproxy_sso`
cookie's sliding idle deadline and absolute cap, and also size `selfieproxy-identity-provider`'s own
login session (`sso.session-idle-minutes`/`sso.session-max-minutes`, `IdpSessionService`) — the
session that makes sign-on actually silent between domains, since a valid one lets a second
single-sign-on-protected domain's authorization round trip skip the login form entirely — see
`selfieproxy-reverseproxy/CLAUDE.md`'s OIDC section. Both apply to every server alike, and a change
reaches sessions that already exist too. (Per-server limits existed briefly in the unreleased commit
2b1f9f4 and were removed again on 2026-12-17: the user didn't want different timers per server, and
with Remember me they made the behaviour too hard to explain.) `SSO_REMEMBER_ME_DAYS` (default `30`, `0` = not offered)
is read by `selfieproxy-identity-provider` alone (`sso.remember-me-days`): a login made with
"Remember me" ticked keeps the IdP's own session for that many days, with no idle limit and surviving
a browser restart. Never for the admin (`IdpSessionService.startSession` ignores the tick for
an admin login): the admin can reach the portal, the console and every homelab, so a 30-day login
in some browser is too much. The checkbox is still shown, since the login page can't know who is
logging in before the form is sent. boringproxy knows nothing of it -- every server keeps its normal limits, and when
one of its sessions ends the IdP logs the user straight back in. Kept this simple deliberately: an
earlier version also stretched boringproxy's own limits, which was too hard to explain. Both services persist
their side of every login so a restart doesn't log anyone out (`data/selfieproxy/login-sessions.json`,
token hashes only; `data/reverseproxy/storage/selfieproxy_sso_sessions.json`, holds refresh tokens),
and boringproxy checks each session in use with the IdP every 5 minutes, so removing a user, changing
a password or logging out anywhere ends that login's sessions on every server within that time. The colocated homelab's name is hardcoded to
`selfieproxy-internal-agent` on both sides (docker-compose.yaml's selfieproxy-localsites-agent service
and selfieproxy-portal's `this-server.agent-name`) rather than even optionally env-configurable,
since the two must always match. Agent hosts are out of scope for this repo entirely — there's
no compose file or `.env` template for them here. An agent connects with just a name and a
server-generated secret (`AGENT_NAME`/`AGENT_SECRET`) issued from the admin portal's Agents
page, plus the boringproxy admin domain to dial (`REVERSE_PROXY_LISTENER_SUBDOMAIN.PRIMARY_DOMAIN` from this
server's `.env`); the portal itself is the source of guidance for running that agent process.
`STEALTH_MODE` (default `false`) disguises every agent's SSH reverse tunnel as HTTPS on port 443
instead of dialing port 22 directly -- for homelabs on networks that only allow outbound `80`/`443`
(corporate firewalls, hotel/campus Wi-Fi, some mobile carriers), which block port 22 entirely.
Rather than a separate protocol-multiplexer process (e.g. `sslh`) sharing port 443 with
boringproxy's own HTTPS listener -- which would need `NET_ADMIN`/TPROXY/iptables to preserve the
real client IP, and would silently reintroduce the client-IP-spoofing problem `-behind-proxy`'s
removal (above) closed off if run in its simpler, non-transparent mode -- this is handled entirely
in-process by `selfieproxy-reverseproxy` (its `-stealth-mode` flag, see
`selfieproxy-reverseproxy/CLAUDE.md`'s "What this is"/"Connection flow" sections for the full
design): the connection is real-TLS-terminated against the admin domain's already-managed cert and
marked with a custom ALPN protocol ID, so it's indistinguishable from ordinary HTTPS to that domain
to any network-level inspection, then the decrypted bytes are piped to the host's real, unconfigurable
sshd on port 22. No new subdomain, DNS record, or cert is needed -- agents already dial the admin
domain for SSH. Toggling `STEALTH_MODE` is a global switch, not a per-homelab setting: every
connected agent picks up the new `ServerPort`/`SshTls` values on its next poll and re-bores all its
tunnels (the same `SyncTunnels` diff-and-restart mechanism already used for any tunnel change).
There is deliberately no `LETSENCRYPT_EMAIL`/`-acme-email` setting anymore (removed 2026-10):
`-accept-ca-terms` alone issues certs unattended, Let's Encrypt stopped sending expiry emails in
2025, and the setting was actively harmful -- certmagic keeps one ACME account per email address,
so changing it silently switched accounts, after which every ARI renewal of a cert issued under the
old account fails with `403 ... Could not validate ARI 'replaces' field` (certmagic's own fallback
for that is unreachable, see `selfieproxy-reverseproxy/cert_events.go`). The flag is still
*accepted* by both binary roles, but ignored, so an older `docker-compose.yaml` passing it doesn't
crash on an unknown flag. With no email configured, certmagic reuses the most recently written
account in `certmagic/acme/<ca>/users/` (`mostRecentAccountEmail`), or creates `default` on a fresh
install -- so removing the email does *not* switch an existing deployment's account (confirmed on
the test server: it kept renewing as `ask@me.com`), and the account can no longer change at all. A
mismatch that already exists (eg. account files lost, as on the live server 2026-10) is self-healed
once per cert by `cert_events.go`'s certmagic `OnEvent` hook (see
`selfieproxy-reverseproxy/CLAUDE.md`'s "Certificate events" section).
`data/reverseproxy/storage` and `data/reverseproxy/certmagic` persist the boringproxy database and
TLS certs across restarts (`data/reverseproxy/this-server-certmagic` is a leftover, no-longer-mounted
directory from before the agent role's cert-dir was removed -- safe to delete, kept only because
`data/` isn't committed and nothing here auto-prunes it);
`data/selfieproxy` persists selfieproxy-portal's own exposed-server records (see ServerStore in
`selfieproxy-portal/CLAUDE.md`-adjacent code — boringproxy's own Tunnel schema can't represent
everything Selfie Proxy needs, eg. homelab protocol), the completely separate Local Website
records (LocalWebsiteStore — Local Websites don't share ServerStore/the Servers
page at all, by design), the selfieproxy-localsites-agent secret file, and the `sites`/`sites-conf`
directories `selfieproxy-local-websites` also mounts.

## OIDC clients

The identity provider is also a standard OIDC provider for other software, meant to replace Keycloak completely for Camunda 8 and the user's
own `photos`, `screenmusic` and `familiearchief`. Managed on the portal's OpenID Connect clients page and the edit page of a server
(`selfieproxy-portal/CLAUDE.md`), called programs internally. boringproxy is not one of them: it is the built-in client `selfieproxy`, whose behaviour must stay exactly as it is.

- **`Program`/`ProgramStore`** (`data/selfieproxy/connected-programs.json`). Everything refers to a program by its random `id`, so the
  client ID and all else can change. Types: `WEBSITE` (secret), `BROWSER` (no secret, PKCE required), `SERVICE` (secret, no users).
  Client credentials are for `SERVICE`, and `WEBSITE` with `serviceLogin`.
- **The client secret is stored twice**: a bcrypt hash that logins are checked against, and `encryptedSecret`, encrypted by the portal, only for
  showing it. The identity provider can't read the latter. So a program can always log in after a restore, even if its secret can't be shown.
- **`RedirectAddress`** decides where a code may be sent, with wildcards (`*.example.com`, `https://x.example.com/*`). It compares parsed parts
  and refuses anything a browser could read differently. Never replace that with a text comparison. Also used for logout addresses and CORS.
- **`ProgramAccess`**: a user needs one of the program's user groups, none meaning only the admin. Checked before a code is issued, at the code
  exchange and on every refresh.
- **`TokenMinter`** makes all tokens. A program gets a JWT access token and an ID token, both for 5 minutes, told apart by `typ` (`Bearer`/`ID`).
  `sub` is `User.id`: the Keycloak id for an imported user, so what a program stored under it still matches. Group names are in `groups` and
  in `realm_access.roles`, where Keycloak puts its roles. `is_admin` and `group_ids` are only for boringproxy.
- **The claim `client_id` is only in tokens of a program that logs in as itself.** Camunda takes any token that has it for a machine; a user's
  token has `azp`.
- **`aud`** of an access token is the program's own client ID and nothing else for a user, sent as one text: the user's Photos can't read a list. Only a
  program that logs in as itself gets every other program too, since calling others is all its token is for. Until 2026-12-27 a user's token had
  the others as well. Camunda needs that where a part passes on a user's token (Web Modeler); the user wants to solve that later, eg. with a
  setting per program that is off by default.
- **A server, or an exception of one, can be an OIDC client** (`WebAuth.oidcClientId` -> `Tunnel.OidcClient`, the program's `id`). It is still behind Selfie Proxy: a request
  needs a login of a user with access to the program, or a JWT for it, which Camunda's connectors and job workers send because they can't
  use a login page. The claim `selfieproxy_clients` (program `id`s: in access tokens by the same rule as `aud`, in boringproxy's ID token all that the user may use)
  tells boringproxy who may use what, so changing a program needs no change to a tunnel. See "OIDC servers" in `selfieproxy-reverseproxy/CLAUDE.md`.
- **The login page** and the name on it belong to the program (`Program.loginPageId`, `loginPageName`; without a name the client ID is shown). A server or
  exception that uses the program shows them too, instead of its own (`LoginPages`).
- **Refresh tokens** are given out as a signed JWT with `typ` `Refresh` around the random one of `IdpSessionService`, because the user's Photos reads
  them as Keycloak's (`TokenMinter.wrapRefreshToken`); boringproxy's is still only the random one. They belong to one program, and the refresh itself applies the idle and maximum login limits, since programs don't. For
  `BROWSER` programs they are replaced on every use; using a replaced one after 30 seconds ends that program's login.
- **Keycloak is the de facto standard** (the user's decision): where the OIDC standard leaves something open, do what Keycloak does, and keep it that way.
- **Fields that only Keycloak has**: `session_state` (the `sid` of the tokens) in the redirect with the code, and with the tokens `session_state`,
  `refresh_expires_in` and `not-before-policy`. The user's own software was written for Keycloak and reads them. boringproxy doesn't get them.
- **Keycloak's paths work too** (`KeycloakPaths`): `/protocol/openid-connect/` `auth`, `token`, `certs`, `userinfo` and `logout` below the issuer are the
  same endpoints, for software that has them fixed. The discovery document gives the short ones. There is no `/realms/<name>`.
- **Every refused login or token request is logged** with its reason, and every code exchange that worked. Never log a code, token or secret there.
- Endpoints besides `/authorize` and `/token`: `/userinfo`, `/logout` (only back to an address registered for the program), CORS for `BROWSER`
  programs (`CorsFilter`), and discovery. Not there: consent, dynamic registration, introspection, revocation, and Keycloak's admin API.

## Migrating users from Keycloak

Users can be moved over from a Keycloak realm and keep their passwords. The input is either Keycloak's
own realm export (`{"realm": ..., "users": [...]}`, from `kc.sh export` or the admin console's partial
export with users) or a prepared `users.json`: an array in `User` shape with `passwordHash: null` and a
`legacyPasswordHash` of the form
`argon2id$v=1.3$m=<KiB>$t=<iterations>$p=<parallelism>$<base64 salt>$<base64 32-byte hash>` (Keycloak's
raw values). From a realm export, `LegacyMigrationImporter` takes each user's `password` credential
(the Argon2 parameters in `credentialData`, the salt and hash in `secretData`) and builds that same string;
`enabled: false` becomes `disabled`. Keycloak's user id becomes `User.id`, and each realm role becomes a user group with the same name and
the same users, except the ones Keycloak gives everyone. `firstName`, `lastName` and `email` are taken over, and two attributes:
`locale`, and `familiearchief_person_nr`/`familiearchief-personnr` (two spellings of the same thing in the
user's realm) as `familie_archief_person_nr`. An email that is invalid or already in use is left out. Users without a password (eg. `service-account-*`) or with a non-Argon2id
hash (older Keycloak's pbkdf2) are skipped. To import:

1. Copy it to `data/selfieproxy/users-migrate.json`, next to `users.json`
   (or point `USERS_MIGRATE_FILE_PATH` elsewhere).
2. Restart `selfieproxy-identity-provider`. `LegacyMigrationImporter` runs once at startup and logs
   `User migration from ...: N imported [...], M skipped {...}, K existing completed [...]`, with usernames and reasons only. Then it
   renames the file to `users-migrate.json.done`, or to `.error` if it is neither a JSON array nor a realm export. Startup never
   fails because of this file. Entries are skipped if they have a blank username, use the admin's
   username, have a `passwordHash`, or have a
   `legacyPasswordHash` that can't be read. A user that already exists only
   gets the names, email and attributes it doesn't have yet, the Keycloak id and its groups (`completed`), or is skipped if there is nothing new; its
   password and `disabled` never change. To run it again, copy the file in again.
3. Users log in with their Keycloak password. `LegacyPasswordVerifier` checks it with Bouncy Castle's
   Argon2, as Keycloak does. The first successful login stores a bcrypt hash and removes
   `legacyPasswordHash`. If an admin sets a new password, that removes it too.
4. Delete `users.json`, `users-migrate.json.done` and any `.error` file afterwards: they contain password hashes.

Configuration exports include migrated users who haven't logged in yet. `/internal/users-export` gives
them `legacyPasswordHash` with a null `passwordHash`, the portal keeps it in `BackupManifest.users`, and
`/internal/users-import` stores it again as a legacy credential. On the restored server they log in with
their Keycloak password and are upgraded to bcrypt there. Importing over an existing user replaces their
credential either way (`UserStore.replaceCredentials`).

## Automatic configuration copies (disaster recovery)

Every external homelab agent started with `-daily-backup-time HH:MM` (24-hour, UTC; copies are off
when it isn't set) and a `./selfieproxy-backups:/backups` bind mount -- both always in the portal's
generated connect snippet, with `03:00` -- downloads the complete configuration export of this
server once a day at that time (a copy time missed while the agent is down is simply skipped),
so it can be restored on a new server if this one becomes unreachable -- the operator-facing
procedure is the "Backup and restore" chapter of `README.md`. The copy includes users (password hashes) and every
Server's stored passwords/tokens, the latter encrypted with `age` to a key the agent generates and
keeps beside the copies (`/backups/selfieproxy-agent.key`); the server never stores that key. The
TLS certificates (with private keys) are in it too, encrypted to the same key, so a restore with
the key doesn't have to request every certificate again. Flow:
agent `GET /api/configuration-export?recipient=age1...` on the admin domain (agent-scoped token
only) -> boringproxy forwards it to the portal's `GET /internal/configuration-export` on
`127.0.0.1:8081` with the internal REST token -> the portal streams the ZIP. Agents report status
hourly (`POST /api/configuration-export/status`, in-memory in boringproxy), shown on the portal's
Export configuration page and Homelabs list (a homelab that never reports shows as Off). The colocated
`selfieproxy-localsites-agent` doesn't pass `-daily-backup-time`, so it makes none. Details: `selfieproxy-reverseproxy/CLAUDE.md`'s "Automatic configuration
copies" and `selfieproxy-portal/CLAUDE.md`'s "Backup and restore".

## Working on this repo

- Changes to the reverse-tunnel engine itself (tunnel lifecycle, TLS termination, the
  JSON API, the web UI templates) belong in `selfieproxy-reverseproxy/` — see
  `selfieproxy-reverseproxy/CLAUDE.md`.
- Changes to the admin-facing product (login, exposed-server management, homelab
  selection) belong in `selfieproxy-portal/` — see `selfieproxy-portal/CLAUDE.md` for the intended behavior.
- Changes to how the pieces are deployed together (compose files, `.env` shape, volume
  layout) belong at this root level.
