# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working on `selfieproxy-portal`,
the admin-facing product. See the root `CLAUDE.md` for how this module fits into the rest of the
repo, and `selfieproxy-reverseproxy/CLAUDE.md` for the underlying tunnel engine this portal manages.

## Product principles (KISS)

- The portal is kept as simple as possible, deliberately hiding complex network setup from the
  user. This is the main design pressure on every UI decision here: prefer fewer steps and fewer
  concepts over configurability.
- The portal itself stays single-operator: one admin account manages many Homelabs, and only that
  admin can ever reach the portal. Selfie Proxy as a whole, though, also supports login-only Users
  (see "Login" below) who can authenticate to Servers protected with single sign on but never the portal --
  keep that distinction in mind rather than assuming every login is the admin.
- A Homelab exposes several web services to the internet as subdomains of the Selfie Proxy domain.
- boringproxy terminology ("Client", "Tunnel") must never leak into the portal UI — it only adds
  confusion for the non-networking audience this product targets. Internally the portal maps its
  own concepts onto boringproxy's (see "Mapping to the boringproxy data model" below), but nothing
  user-facing should say "tunnel" or "client".

## Login

The portal has no login of its own (see root `CLAUDE.md`'s "Running" section for the full
single sign on/env-var picture) — boringproxy gates the portal domain before any request reaches this
container. After a successful login the user lands on `/`, which redirects to the Servers page
if at least one Server is already configured, or the Homelabs page otherwise (`AgentController.landing`)
-- a fresh install has nothing to show on Servers yet, so it makes more sense to land where the
admin still has to act first (connecting a Homelab). The Homelabs page itself lives at
`/homelabs`, a stable URL independent of this landing-page logic (the nav's "Homelabs" tab and
every homelab-management redirect target it directly, not `/`).

- A Server's Web protocol picks exactly one of four gates, the "Security"
  dropdown on its edit page (`WebAuthMethod`, `WebConfig.authMethod`) -- see the "Servers" section
  below for the UI and the "Security" subsection for what each one does on the wire.
  Single sign on is one of the four and is the default for a new Server. All four are available
  for both HTTP and HTTPS homelab servers, since a Server's Web protocol is always end-to-end
  encrypted (boringproxy's `"server"` TLS termination either way, hardcoded in `TunnelMapper`).
  The edit page used to expose an "Advanced settings" picker letting the admin choose two alternate
  HTTPS connectivity modes (a `TlsMode.BYO_CERT`/`HOP_BY_HOP` enum, which boringproxy never
  HTTP-parses and so can't gate at all); both that picker and the `TlsMode` enum itself are gone
  from the Java code entirely -- every Web protocol submitted through the portal is `"server"`.
- Light/Dark follows the browser's own `prefers-color-scheme` (the OS setting), with no setting of
  its own: `style.css` in both this module and `selfieproxy-identity-provider` puts the dark colors
  under `@media (prefers-color-scheme: dark)`, so the login/change-password/logged-out pages follow
  it too. A login page's light/dark background images are both handed to the page as
  `--login-bg-light`/`--login-bg-dark` on `<body>` and the CSS picks one. (Until 2026-12 this was a
  manual toggle in the Settings menu persisted to `theme.json` -- removed; an old configuration
  export's `theme` field is ignored on import, `@JsonIgnoreProperties` on `BackupManifest`.) This
  is unrelated to `selfieproxy-remote-console`'s own Dracula/Light/Dark/Solarized Dark xterm.js
  terminal color themes for the SSH console -- that's a separate, independent per-session setting.
- The topbar's Settings menu (`fragments/layout.html`) has three groups with a bold heading and a line between them, in this fixed order (the user's
  choice): **General** -- "Domain management" (`/domains`, see "Domains"), "Language management" (`/languages`); **Backup and restore** --
  "Backup configuration" (`/export-configuration`), "Restore configuration" (`/import-configuration`); **Authentication** -- "Users" (`/users`, `web/UsersController.java`), "User groups", "OpenID Connect clients",
  "Login pages". "Log out" is always last, below a line of its own. The Users page shares
  the portal's own look/topbar/logo
  like every other page here, but its data and validation (`UserStore`/`AdminUserStore`/
  `PasswordPolicy`) still live in `selfieproxy-identity-provider` -- `UsersController` is a thin
  client of `InternalUsersController`, identity-provider's own internal-only REST API, reached
  through `IdentityProviderClient` over the Docker bridge network only (never the public domain;
  see root `CLAUDE.md`'s "Running" section for how that API stays unreachable from the internet).
  This split exists because identity-provider is the one that actually checks a User's/the admin's
  credentials on login, so it has to remain the source of truth for that data; only the UI moved
  here. There is no separate "Change username / password" entry: the admin's own username and
  password are changed from the Users page's admin row (Edit / Change password) like any other
  row, rather than through a standalone self-service page -- `selfieproxy-identity-provider`'s old
  `/account` page and `AccountController` were removed once the Users page's admin row covered the
  same ground. Non-admin Users *are* included in a configuration export/import (username + bcrypt
  hash, or `legacyPasswordHash` for a Keycloak-migrated user who hasn't logged in yet -- see root
  `CLAUDE.md`'s "Migrating users from Keycloak"; `BackupManifest.users`, read/written through `IdentityProviderClient.exportUsers`/
  `importUser`); the admin account and the IdP's RSA signing
  key never are (see "Backup and restore"). The user-facing
  labels and URLs say
  "export"/"import configuration"; the Java domain types underneath (`BackupService`,
  `BackupController`, `RestoreSelection`, `RestoreResult`, templates named `backup.html`/
  `restore.html`/`restore-picker.html`) keep the shorter "backup"/"restore" naming (see "Backup
  and restore" below), the same kind of internal-vs-UI naming split as Homelab/Agent. Unlike that
  pair, "Server" is no longer split from its internal Java name -- `Server`/`ServerStore`/
  `ServerController` match the user-facing term directly (see "Mapping to the boringproxy data
  model" below for what's still split: the underlying BoringProxy Tunnel). Log out ends the portal's own session and clears boringproxy's single sign on cookie for
  the portal domain, landing on a confirmation page served by `selfieproxy-identity-provider` with
  a link back into the portal — which immediately requires logging in again, since both session
  and cookie are gone.

### Users page

`/users` (`UsersController`, `users.html`) lists the admin first, then every User alphabetically,
with **Last login** (`lastLoginAt`, the last time the password was typed -- a silent login to another
server doesn't count; rendered as UTC on the server and switched to the browser's local time by
`users.js`, "Never" if none) and **Session** (`UsersController.sessionText`): "Active, 24 min left",
"Active, 27 days left (Remember me)", "Not logged in" or "Disabled". The time left is when the
password has to be typed again unless there's activity first -- the identity provider's own login
(`IdpSessionService.activeLogins`, the longest-lasting one if the user is logged in on several
browsers). Activity on a server reaches it only through boringproxy's 5-minute regular check, so it
can be up to 5 minutes behind.

Adding a User takes a username, an email or both, plus a password. A username left empty becomes the
email (`InternalUsersController.usernameOrEmail`), on editing too, where that is a rename. Changing only
the email leaves the username alone. First and last name are optional. No username or email may equal
another account's username or email (`UserStore.checkFree`), since both work on the login page.

While adding a User the user name field follows the email as it is typed, until something else is typed
there (`users.js`); when editing only after it was emptied. The label is "User name", not "Username",
everywhere in the UI.

Passwords need 10 characters for Users and 12 for the admin, with a capital, a small letter and a digit
(`PasswordPolicy`); a new one may equal the current one. Checked only when set, never at login.

**Attributes** (a button that opens and closes a list of name/value rows with Remove, `users.js`;
always closed at first, also when the user already has attributes) are free names and values, never validated; every one becomes a top-level claim in
the user's ID token. Saving replaces the whole list. The identity provider stores a value typed as a
plain whole number as a JSON number (`UserProfiles.attributes`: `123` yes; `007`, `1.5` and `+31` stay
text). Claims the identity provider sets itself can't be replaced by an attribute, in any casing
(`TokenMinter.RESERVED_CLAIMS`), because boringproxy reads claim names ignoring case.

The admin has no names, email or attributes: the edit page doesn't show them and the API ignores them.
Changing only these fields logs nobody out; the token has the new values at the next refresh.

### User groups

`/user-groups` (`UserGroupsController`), below Users in the Settings menu. The groups and their members live in `selfieproxy-identity-provider` (`UserGroupStore`, `User.groups`), the
groups of a server in `WebConfig.groups`. Everything refers to a group by its random id, never its name, so a
rename changes one record and a new group with an old name doesn't inherit its access.

- **Administrators** is built in: only the admin is in it, it can't be changed, and its name can't be used (all
  enforced by the identity provider). It has no id and isn't stored. The portal doesn't show it anywhere; only the
  token has it. The admin can open every server without it.
- A group's members can be chosen on its own page and on each user's page. The group page sends the whole list
  (`/internal/user-groups/{id}/members`), which returns who was added or taken out, and only their sessions end.
- A server has zero or more groups; a user needs one of them. **None means only the admin gets in**, never
  everyone. That is also how servers and users from before user groups existed behave.
- Only for `WebAuthMethod.SSO`. The groups are kept when another method is selected, but only sent to
  boringproxy (`sso-groups`, `TunnelMapper`) under SSO.
- `ServerForm.webGroupsShown` tells "nothing ticked" apart from a page without the checkboxes (the
  identity provider was unreachable), which keeps the stored groups.
- Changing a user's groups ends their boringproxy sessions (`UsersController.endSessions`). They are still logged
  in at the identity provider, so the next request silently gets a session with the new groups.
- Removing a group takes it off all users and servers and ends its members' sessions. The live tunnels keep the
  id until they are next recreated, which is harmless: nobody has it any more.
- An already open WebSocket or download isn't cut off when access is taken away.

### OIDC clients

"OpenID Connect clients", `/oidc-clients` (`ProgramsController`), below User groups in the Settings menu: other software whose users log in with their Selfie Proxy
account, see root `CLAUDE.md`'s "OIDC clients". They live in `selfieproxy-identity-provider` and are called programs internally; this page is a
thin client of `InternalProgramsController`. Each choice has the standard OIDC
term first, because the other software asks for it by that name, then the kind of application.

- The **authentication flow** (`SoftwareType`) comes first, since it decides which other fields there are. It is the type and `serviceLogin` of a
  `ProgramDto`: `SERVER` = `WEBSITE`, `BROWSER` = `BROWSER`, `SERVICE` = `SERVICE`, `SERVER_AND_SERVICE` = `WEBSITE` with `serviceLogin`
  (Camunda's Orchestration cluster). The most common one is first and the default. PKCE is accepted for all, but only required for `BROWSER`.
- The client secret can be shown, copied, typed or generated (`oidc-client.js`). The portal encrypts it with
  `NetworkServiceCredentialCipher` before sending both forms to the identity provider. It is never in the page: `GET /oidc-clients/{id}/secret`
  returns it only when it is shown or copied. An empty field keeps the current one. "Unchanged" in the field means there is one that can't be shown.
- Fields that don't apply are hidden by the script and dropped by the identity provider.
- Redirect URIs are a list with a field each (`.address-list`); empty ones are left out when saving. A new client starts with the whole primary domain (`ProgramForm.forNew`).
- **Login page** and **Name on the login page** are only there for flows with a login page, so not for `SERVICE`.
- The addresses behind **Connection URIs** (`ProgramsController.Address`) are those of the identity provider's `DiscoveryController`: change both together.
- There is no audiences field, see `aud` in root `CLAUDE.md`.
- Changed user groups need no ended sessions: the identity provider checks them at every refresh, at most 5 minutes later.
- The same fields (`fragments/oidc-client.html`) are in a dialog on the edit page of a server, so that unsaved changes there are kept. It
  posts to `/oidc-clients/dialog`, which answers in JSON.
- A client that a server or an exception uses can't be removed.
- A server can use a `SERVICE` client too, for a REST service without a login of its own: only JWTs get in, and the admin.

### Login pages and languages

What the identity provider shows comes from three places in the portal: how it looks from a login page, the texts
from a language, the name from the Server.

**Login pages** (Settings > Login pages, `LoginPagesController`), one chosen per Server on its edit page, or per OIDC client, which then applies to every
Server and exception that uses the client:

- **Default** is built in, can't be edited or removed, and isn't stored: it is what every Server without a (still
  existing) login page gets, and always the portal and the console.
- A `LoginPage` has a unique name (only shown in the portal), a light and a dark background image, and the logo and
  the footer on/off. Stored in `data/selfieproxy/login-pages.json` (`LoginPageStore`) and
  `login-pages/<id>-light|dark.<ext>` (`LoginPageImageStore`).
- Removing one gives its Servers the Default one (`ServerStore.removeLoginPage`).

**Languages** (Settings > Language management, `LanguagesController`), used by every login page, Default included:

- Most languages are part of Selfie Proxy: `login-languages.json` in the identity provider's JAR (name, locales and
  texts; written by Claude, not checked by native speakers), read into memory at startup. They can't be changed or
  removed and are never in an export. The portal only knows their names and locales, from `GET /internal/login-languages`
  (`BuiltInLanguages`, asked for once). An entry per wording, so Traditional Chinese, European Portuguese and Nynorsk have
  their own.
- The admin can add others, one locale each: a `LoginLanguageText` has all texts of the login and logged-out pages,
  errors included, and none may be empty. Stored by language code in `data/selfieproxy/login-languages.json`
  (`LoginLanguageStore`). A locale that is part of Selfie Proxy can't be added, and is ignored if it is in that file
  or in an import anyway.
- `LoginLanguages`, the languages that can be added, is Chrome's own list minus the ones above. The picker is an
  overlay with a search box (`edit-language.js`).
- The name of the server always follows "Welcome to", and the fixed name "Selfie Proxy" always follows "Protected
  by" in the footer, which also links to GitHub. Neither name is part of a text.
- The change-password page (only the admin sees it), the error page and the portal itself are English only.

**The identity provider** (`LoginPages`, `LoginLanguages`) picks the login page and name by domain -- boringproxy only
says which domain is being opened (`login_domain`), so nobody can put their own text on the login page with a link.
The portal and the console are named "Selfie Proxy". The language is the first of the browser's preferences that
exists, each tried exactly and then in general (`nl-SR`, then `nl`), or else English; a User's `locale` attribute is
ignored on purpose. Unreadable files cost the login page or the language, never the login.

### Enabling and disabling a User

A User's edit page (never the admin's) has an **Enabled** switch (`.switch` in style.css, a real
checkbox). Saving it off:
- the identity provider ends all of the user's logins (`IdpSessionService.endLoginsOf`), and treats
  a disabled user like a changed password (`credentialsUnchanged`), so no silent login or refresh
  works either;
- the portal calls boringproxy's `DELETE /rest/sso-sessions?subject=<username>`
  (`BoringProxyClient.endSsoSessions`), so every server logs them out at their next request instead
  of at the next regular check. A failure there is only logged, the regular check covers it.
- the login page refuses them with "This account is disabled.", but only after the correct
  password, so it doesn't reveal which accounts exist.

Removing a User, renaming one or changing their password also ends their sessions at once the same
way (the user's call, 2026-12-17). Not for the admin row: changing the admin's own password from
this page would otherwise log the admin out of the portal mid-edit. Enabling again restores nothing;
the user simply logs in. `disabled`, the names, email, attributes and user groups are in the configuration export/import (`BackupUser`;
`disabled` absent in older exports = enabled, `attributes` absent = an existing user keeps its profile); `lastLoginAt` is not, it's history rather than configuration.

## Domains

- Selfie Proxy always has one **primary domain** (`PRIMARY_DOMAIN` in `.env`), fixed for the life of
  the deployment — it's needed to reach the portal/identity-provider before anything else exists, so
  it can never be renamed or removed. The admin can register any number of additional domains
  afterward through the "Domains" Settings-menu page (`/domains`, `web/DomainsController.java`) --
  called "secondary domains" internally (`DomainStore`/`DomainService`, `data/selfieproxy/domains.json`)
  but never described as "secondary" anywhere in the UI, since the user only ever sees "a domain", not
  a primary/secondary hierarchy.
- The Domains list shows the primary domain first (labeled "Primary", no Edit control -- it's not a
  row this page can act on), then every registered domain alphabetically, each with a status: **OK**
  when its DNS resolves to this server's own address, **Error** otherwise (`DomainService.statusOf`,
  reusing the same IP-resolution trick `check-prerequisites.sh` relies on at startup -- resolve the
  primary domain to get "this server's IP", no external lookup needed). Adding a domain only checks
  its syntax and uniqueness, not that its DNS is already correct -- that's exactly what the status
  column is for after the fact.
- Editing a domain's page shows a plain-language explanation of where its DNS currently points versus
  where it should, above the rename field, whenever its status is Error (`DomainService.dnsExplanation`).
  Renaming a domain **cascades**: every Server/Local Website already using it gets its tunnel
  recreated under the new domain (the same delete-tunnel-then-recreate-with-a-2s-wait pattern an
  ordinary edit already uses, just applied in bulk -- brief downtime for the affected items, which is
  accepted since this is a deliberate admin action), and a Local Website's content directory/NGINX
  config moves with it. A failure on one item is recorded and never blocks the rest of the rename.
  Removing a domain has **no cascade at all** -- any Server/Local Website still using it keeps
  working exactly as before, just flagged with a warning on its own list row (see "Servers"/"Local
  websites" below), since Selfie Proxy no longer tracks that domain but the
  underlying tunnel is untouched.
- Every place a domain is chosen (Add Server, Add Local Website's "Subdomain of ..." mode, the
  import wizard's per-item domain picker) lists the primary domain first, labeled e.g.
  `example.com (primary)`, then every other registered domain alphabetically with no special label.

## Homelabs

- Each exposed web service is bound to one subdomain of whichever domain it's assigned to (see
  "Domains" above), composing a FQDN automatically (subdomain `music` on domain `example.com` becomes
  `music.example.com`). The subdomain is optional only when Web is enabled -- leaving it blank exposes
  the website at the bare domain itself (`example.com`), including the primary domain, since nothing
  else listens on it bare (the fixed `proxylistener`/`selfieproxy`/`auth`/`console` subdomains are all
  subdomains *of* the primary domain, never the primary domain itself). A Server with no Web protocol
  (Terminal/Remote Desktop/Port Forwarding only) requires a subdomain: none of those three route over
  the visible subdomain at all (each gets its own separately-generated hidden tunnel address, see
  `HiddenTunnelFqdnAssigner`), so a blank one would buy nothing while leaving the subdomain -- the
  admin's only handle for finding and editing this Server again -- meaningless, and would silently
  collide with any other same-domain, no-Web Server also left blank (see Validation below).
- The Homelabs page and the Servers page are two views over related data, not two
  separate concepts: a Homelab corresponds to one Agent (see Agents page below) and is managed
  there, not on the Servers page.

## Agents

- Agents are the connecting boringproxy-agent processes (one per Homelab) that open tunnels back
  to the Selfie Proxy server. Each has a name chosen by the user and a secret generated by the
  server.
- The Agents page lists all agents. For each, the user can view/reveal its current secret,
  generate a new one (invalidating the old), rename the agent, or remove it.
- A default agent (name `my-homelab` unless overridden via `DEFAULT_HOMELAB`) is created
  automatically the first time the portal starts, with a freshly generated secret (see
  `AgentBootstrap`).
- The boringproxy server only accepts connections from agents already in this list — an agent's
  secret is a boringproxy access token scoped to that agent's name, so it can't be used to act as,
  or register, any other agent.
- To deploy an agent, the user copies its name and secret from this page and runs the agent
  process on the homelab host — guidance for doing so comes from the portal itself, not from a
  compose file or `.env` template in this repo. Agent host requirement: Linux only (amd64 or
  64-bit arm), with outbound internet access — the generated connect snippet (`agents.js`'s
  `renderConnectInfo`) runs the agent container with `network_mode: host`/`--network host` so it
  inherits the homelab host's own `/etc/resolv.conf` and can resolve the homelab's local-DNS
  hostnames; this rules out Docker Desktop (macOS/Windows), same as the server's own host
  requirement. Unlike the server role (which needs root for `/root/.ssh` and low-port binding, and
  stays root), the agent doesn't need to run as root at all -- confirmed live against a real
  homelab. The generated snippet shows `--user 1000:1000`/`user: "1000:1000"` as a **commented-out,
  optional** line rather than an applied default (`# user: "1000:1000"  # Optional, replace with
  another UID:GID to avoid running as root.`), since any UID/GID works equally well here: the
  only volume is the optional `./selfieproxy-backups:/backups` (see "Backup and restore"'s automatic copies --
  an operator running with `user:` must own that folder), so `1000` was never actually load-bearing for this role -- it's simply a convenient default matching the
  `boreagent` uid `1000` baked into the image (`Dockerfile`), which exists for this optional use
  here; the colocated `selfieproxy-localsites-agent` (root `CLAUDE.md`'s "Running" section) runs as
  root instead, since it's trusted server-side infrastructure, not a user-run homelab agent --
  operators are free to pick whichever UID:GID they already use on their own homelab host. The snippet
  has no certificate volume: the agent role's old `-cert-dir` flag was removed entirely (`cmd/boringproxy/main.go`, no longer even
  parsed for the `agent` subcommand) rather than just hardcoded, once tracing `agent.go` confirmed
  its only write (`certConfig.ManageSync`, gated on `Tunnel.TlsTermination` being
  `"client"`/`"client-tls"`) can never actually fire in this product -- `TunnelMapper` (the single
  place every tunnel the portal creates goes through) only ever emits `"server"`/`"passthrough"`,
  and the old `TlsMode.BYO_CERT`/`HOP_BY_HOP` enum that would have produced those other two values
  is gone from the Java codebase entirely, not merely hidden behind a removed UI picker. So the
  agent binary never writes a certificate anywhere in this product -- only the *server* role does
  (its own separate `-cert-dir`, `boringproxy.go`, unrelated flag/code path) -- and there's nothing
  for a volume to back. Both snippets always include `-daily-backup-time 03:00` and the one volume
  `./selfieproxy-backups:/backups`, each flag with a one-line comment (no checkbox, no explanatory
  text, no `mkdir` step on the page -- the user's call, kept minimal; Docker creates the folder,
  and an agent run with `user:` that can't write it reports `not-writable` with a `chown` hint).
  The folder holds the configuration copies and the agent key, see "Backup and restore". Both
  snippets also pass `-backup-local-websites` (on by default in the snippets since 2026-12-13, the
  user's call; the agent flag itself still defaults to off), so copies also save local website
  files; an operator removes it to keep copies small. Leaving
  out `-daily-backup-time` turns copies off; the agent defaults to none.

## Servers

A Server is not a single-protocol thing -- one Server can simultaneously expose up to four
independent protocols (Web, Terminal, Remote Desktop, Port Forwarding, see "Editing, adding, and
removing a Server" below), each becoming its own boringproxy tunnel (`TunnelMapper`). There is no
"Type"/"Mode" choice anymore (the old Web-server-vs-Network-service, TCP/SSH/RDP/VNC-exclusive
model, and the `NetworkServiceLabel`-derived internal Name it required, are gone) -- every protocol
is just an independent enable checkbox on the same Server, sharing one Homelab and one homelab-side
host/IP.

- The top of the page manages Homelab selection: a dropdown of Homelab names in alphabetical
  order, first one auto-selected. The user cannot add or delete Homelabs from this page.
- Servers are listed with sortable column headers (Domain, Homelab, Address --
  click any header to sort ascending/descending, plain client-side JS,
  `static/js/sortable-table.js`, no server round-trip), and two independently remembered filter
  dropdowns side by side above the table (`DomainFilterPreferenceStore`, persisted across page
  loads and logins): "Filter by domain" (populated from every registered domain, see "Domains")
  and "Filter by homelab" (populated from every Homelab). Each row shows the Domain column as the
  Server's full fully-qualified domain name (`server.fqdn()` -- subdomain plus domain, or just the
  bare domain if the subdomain is blank; there is no separate Name column anymore, and no separate
  user-entered Name field), with a warning icon if that domain was since removed from the Domains
  page (the Server keeps working, it's just orphaned from Selfie Proxy's own domain registry) and/or
  a second warning icon if the Server's homelab no longer exists, then the Homelab, then the
  Address (`Server.homelabAddress()` -- the host plus every enabled protocol's Homelab
  server port, deduplicated and comma-separated, Port Forwarding's included, eg.
  `192.168.1.22:443,22`; the column still sorts by host alone), then three independent columns --
  **Web**, **Terminal**, **Remote desktop**
  -- each showing a **Connect** button only when that Server has that protocol enabled (blank
  otherwise; Port Forwarding is never shown as a column here, its entries stay hidden). Web's
  Connect opens the Server's own public URL directly in a new tab; Terminal's/Remote desktop's
  open the browser console flow instead (see "Connecting to a Server's Terminal or Remote Desktop"
  below). There is no separate "not exposed to the internet" indicator anywhere on this list, since
  which Connect buttons a row shows already makes that obvious. Whenever a row's Status dot is red
  (`serverStatusMessage` -- homelab disconnected and/or a DNS mismatch of the Server's own FQDN -- checked for every Server whatever its protocols, not just Web, so one rule covers the whole list; see `DashboardController`),
  every Connect button in that row stays visible but is disabled (`aria-disabled="true"` +
  `tabindex="-1"`, `.button-small[aria-disabled="true"]` in style.css -- an `<a>` has no native
  disabled state, and removing `href` instead would also drop its title/styling context) rather
  than hidden, so the row still reads the same at a glance either way.
  Right after the Status dot, a shield icon shows whether the Server is secure
  (`Server.securityWarning()`, the reason is the tooltip): a green check when Web, if enabled, has any
  protection (single sign on, basic authentication or token; exceptions don't matter, protected or not) and Port
  Forwarding isn't used, otherwise an orange exclamation mark. Terminal/Remote Desktop never count
  against it, since the remote console is always behind single sign on.

### Editing, adding, and removing a Server

The edit page has one shared section, then one independent fieldset per protocol, each with its
own enable checkbox -- toggling one on/off never touches the others' fields or their live tunnels
(see `ServerController.syncTunnels`):

- **Shared fields**: **Homelab** (dropdown), **IP or hostname to homelab server** -- one value
  used by every protocol this Server enables, echoed read-only inside each protocol's own fieldset
  next to its own Protocol/port fields (`.host-echo`, kept live via JS as the shared field changes).
- **Web**: HTTP/HTTPS **Protocol** dropdown (defaults its port to 80/443 unless the admin already
  typed a custom one, `bindProtocolPortFollow` in `edit-server.js`), **Homelab server port**, and
  the **Security** dropdown (`webAuth.method`, see the subsection right below).
  **Subdomain**/**Domain** (dropdown, primary domain first) live in the shared
  top-of-form row, composing the FQDN shown live as a label -- they only matter for Web, since
  every other protocol lives on its own hidden, never-shown FQDN (see below) regardless of what
  Subdomain/Domain are set to.
- **Terminal**: always SSH, no Protocol choice. **Homelab server port** (default 22), **Username**
  (optional) and **Password** side by side -- always a real `<input type="password">`, no
  view/reveal button, no private-key option. On edit, the password field shows a `••••••••`
  placeholder when a credential is already stored (a fixed decoy, never the real password) and no
  placeholder otherwise, so it's visually obvious whether one exists without exposing it; leaving
  it blank on edit keeps the previous credential, leaving it blank when adding is allowed too (see
  "Connecting" below for what happens then). Username and Password mirror live into Remote
  Desktop's own Username/Password fields and vice versa (`bindMirrored` -- the common case is the
  same login on the same machine for both).
- **Remote Desktop**: RDP/VNC **Protocol** dropdown (defaults port 3389/5900 the same way Web's
  does), **Homelab server port**, Username/Password (as above). There is no "Accept a self-signed
  certificate" checkbox anymore -- `RemoteDesktopConfig.ignoreCertificate` is hardcoded `true` for
  every Remote Desktop Server (RDP/VNC targets are essentially always self-signed, e.g. Windows'
  own default RDP certificate, so there was never a real choice to expose).
- **Port Forwarding**: up to 8 individual forwarded TCP ports -- never a range, each is its own
  boringproxy tunnel (`MAX_PORT_FORWARDING_ENTRIES` in `ServerController`). Shown as a small table
  (`Homelab server port` | `Port exposed to the internet` | `Description` | blank), modeled on a
  typical router's port-forwarding page: each already-added row stays editable and has a **Remove**
  button (no confirmation needed -- the page's own Cancel already covers "I didn't mean to change
  this"); a trailing blank row is always directly submittable as-is (typing into it and clicking
  the form's OK works without ever clicking the row's own **Add**), and clicking **Add** just turns
  that row into an ordinary already-added one and appends a fresh blank row unless the 8-entry cap
  is reached. Every port
  field is constrained to 1-65535 (`min`/`max`/`step` plus server-side `validatePortRange`); Add
  and direct submit both block, client-side, a homelab-server-port or public-port value that
  duplicates another row already in the table, ahead of the authoritative server-side check.
  **Description** (`PortForwardingConfig.description`) is a plain free-text field, entirely
  optional, purely for the admin's own benefit (eg. "Minecraft server") -- never validated, never
  used by tunnel creation/matching, capped only client-side (`maxlength="200"`) with no
  server-side length check. Included in configuration export/import like every other Server field
  (no `BackupManifest.CURRENT_VERSION` bump needed -- it's a purely additive, nullable field, so an
  older export without it just deserializes with `description == null`). Two static
  warnings are shown above the table: using this is at the admin's own risk (anyone scanning the
  domain can see the port is open), and to make sure the port is open in the firewall too. A third,
  conditional one appears whenever `GatewayPortsChecker.isConfigured()` is false: "Port forwarding
  is disabled until GatewayPorts is configured on the server host" -- informational only, never
  blocks saving, since the admin can't fix a host-level sshd setting from this page (see
  `GatewayPortsChecker` below for why this can be silently broken with no error anywhere else).
  Always TCP -- no protocol choice, since nothing else exists yet (`PortForwardingProtocol`).

  **GatewayPorts**: a Port Forwarding tunnel's public port is bound via a real SSH remote-forward
  through the host's actual sshd (`AllowExternalTcp`/`permitlisten="0.0.0.0:<port>"`, see
  `selfieproxy-reverseproxy/CLAUDE.md`'s `tunnel_manager.go` reference) -- but sshd has its own,
  independent `GatewayPorts` directive gating that (default `no`), which silently forces the bind
  back to loopback-only with no error anywhere: the SSH session and the tunnel both still report
  success, only the public port never actually opens. `GatewayPortsChecker`
  (`domain/GatewayPortsChecker.java`) reads the host's real `/etc/ssh/sshd_config` plus
  `/etc/ssh/sshd_config.d/` -- both bind-mounted read-only into `selfieproxy-portal`
  (`selfieproxy.sshd-config-path`, `docker-compose.yaml`; never the whole `/etc/ssh`, which holds the
  host's private keys) -- and reports whether `GatewayPorts` is `yes`/`clientspecified` (works)
  versus `no`/absent (broken). It follows `Include` (globs sorted, relative to `/etc/ssh`) in order,
  first value wins, stops at the first `Match`, same as sshd -- this matters because README's
  setup script writes `sshd_config.d/00-selfieproxy.conf`, which only Ubuntu's top-of-file
  `Include` brings in; reading the main file alone falsely warned on a correctly configured host
  (fixed 2026-12-13). Surfaced in three places: this edit-page warning; the Servers list's existing red/green
  `status-dot` (`DashboardController.loadServerStatusItems`, alongside the homelab-disconnected/
  DNS-mismatch checks -- reuses that same mechanism, so a Port-Forwarding-only server's row also
  grays out its otherwise-unrelated Web/Terminal/Remote Desktop Connect buttons, an accepted
  tradeoff); and an unconditional startup log banner (`GatewayPortsStartupWarning`, same
  `ApplicationReadyEvent` idiom as `TunnelReconciler`) printed on every boot where it's
  misconfigured, regardless of whether any Server currently uses Port Forwarding.

#### Security (authentication methods)

A dropdown with four choices (`WebAuthMethod`), in this fixed order, defaulting to the first
for a new Server (`ServerController.newServer`):

1. **Protected by Selfie Proxy login (recommended)** (`SSO`) -- boringproxy's single sign on gate, with
   the user groups that get in (see "User groups"), the Server's login page (`WebConfig.loginPageId`, null = Default)
   and its name on it (`WebConfig.loginPageName`, null = the server's subdomain, or its domain without one); see "Login pages and languages".
   Neither is ever sent to boringproxy, so changing them never recreates the tunnel.
   With **Use OpenID Connect (OIDC)** ticked, the first setting (`WebConfig.oidcClientId`, `usesOidc()`), the login page, name and user groups of the chosen OIDC client
   apply instead of the server's, which are hidden but kept, and a JWT for that client is accepted too (`oidc-client`, `TunnelMapper`). An exception can have its own client the same way: Camunda serves several parts at one address, each under its own path.
2. **Protected with basic authentication** (`BASIC`) -- Username + Password.
3. **Protected with API key** (`TOKEN`) -- API key, accepted in both `X-API-Key` and `Authorization: Bearer`.
   Until 2026-12-26 this was called token header and had a mandatory Header name; internally it is still
   token, so servers.json and exports needed no migration. A stored header other than those two
   (`WebAuth.customTokenHeader`) stays the only one accepted, and only then is Header name shown.
4. **Not protected** (`NONE`).

The point of 2 and 3 is that single sign on answers an unauthenticated request with a **302 to the
identity provider**, which a browser follows and an API client cannot -- so a REST service used to
have to choose between being unusable by its own clients and being wide open. Which one to reach
for: Basic is understood by Camunda's REST and MCP Remote Client connectors; the API key is
the only one *every* Camunda connector accepts, since its AI Agent connector (the OpenAI-compatible
provider used for a local Ollama) has no Basic mode, only a static API key it sends as
`Authorization: Bearer <key>`. Camunda's A2A Client connector is a non-starter for any of these at
present -- its v0 element template states outright that setting authentication headers is not
supported yet, for the agent-card fetch or the message send, so an A2A agent can only be gated by
something needing no client-side configuration at all.

The Servers list's Web column badges `BASIC`, `TOKEN` and OIDC (`.status-badge`, `dashboard.html`), but
deliberately shows nothing at all for `SSO` or `NONE` -- single sign on is the ordinary case, and a
"Not protected" warning on every open Server is noise on a list where being open is a perfectly
normal, deliberate choice.

The credentials of whichever method is selected are mandatory -- Basic needs a username and
a password, API key needs a key (`ServerController.validateWebAuth`, mirrored
client-side by `edit-server.js`'s `toggleAuthFields` toggling `required`). Two things the `required` toggle has to account for: an
already-stored credential renders blank behind its decoy placeholder and means "keep the current
one", so it is never marked required; and the whole group is released when the Web row itself is
unchecked, because a required field inside a `display:none` container makes the form unsubmittable
with a browser error naming no field at all.

Exclusive by design, not by accident: boringproxy checks single sign on in its own dispatch
(`boringproxy.go`) *before* a tunnel's credential gate (`http_proxy.go`'s `checkTunnelAuth`), so a
tunnel carrying both would silently only ever honour single sign on. `TunnelMapper.webTunnel`
switches on the method and sends exactly one of `sso-protect`/`password-protect`/`token-protect`.
Switching method and saving discards the previous method's credential rather than parking it.

Both credentials are encrypted at rest in servers.json with the same
`NetworkServiceCredentialCipher` a Terminal/Remote Desktop secret uses, follow the same
blank-means-unchanged / `••••••••` decoy-placeholder convention on edit, and are stripped from a
manual configuration export (`Server.withoutSecrets`) for the same reason -- the ciphertext is
bound to this host's key. Only a homelab agent's automatic copy carries them, re-encrypted to that
agent's own age key (see "Backup and restore"). `TunnelMapper` is the one place they're decrypted,
since boringproxy compares them as plaintext. The key is matched against either the bare value or
the `Bearer <key>` form, so a client that adds the prefix itself and one that doesn't both work,
and the header that held the key is always stripped before the request is forwarded to the homelab (the agent's
own hop to an `HTTP` backend is cleartext, and the backend has no use for it), without a setting for
it (user's call). A different credential in the other header is passed on.

**Exceptions for certain addresses** (the **Exceptions** disclosure below it, `<details class="disclosure">` in `edit-server.html`, collapsed unless there are any): each is
a URL path pattern with **an authentication method of its own**, chosen from the same four and with
the same settings as the server's (`AuthException`; it and `WebConfig` share the `WebAuth` interface,
and `fragments/web-auth.html` renders the fields for both). It works in every direction: an open
login page or health check on a protected server, an API key for `/api/*` next to the Selfie Proxy login,
or a protected `/admin/*` on a server that is **Not protected** (until 2026-12-25 an exception was
always open, and hidden under Not protected).
- An exception replaces the server's method completely; nothing is inherited. A Selfie Proxy login
  without user groups is for the admin only, as for a server.
- Of several matching patterns the most specific one applies, whatever their order: one without a
  wildcard first, then the one with the most other characters. The order is not explained on the page.
- They are kept when the server's own method changes. An exception's own credentials follow the same
  rule as the server's: only those of the selected method are stored, encrypted, and `mapSecrets`
  covers them, so they stay out of a manual export and are re-encrypted in an agent's copy.
- The login page and name of an exception are looked up by the identity provider in servers.json, by
  the pattern that the reverse proxy sends along (`login_exception`).
- Everything about a server's user groups or login pages has to include its exceptions:
  `mapUserGroups`, `mapLoginPages`, `mapOidcClient` and `ssoLogins` do.
- The shield and badges on the Servers list look at the server's own method only.

The rows are bound from indexed names (`webAuthExceptions[3].path`, see `WebAuthForm`); an index is
never reused, so removed rows leave a gap that `ServerController` skips. The hidden `originalPath`
finds the stored password when it is left blank, also after the address was changed. A new row starts
as Not protected, or as Selfie Proxy login on a server that isn't protected or uses OIDC. User groups are shown
next to each other here, unlike on the edit user page.

Patterns use one wildcard only -- `*` matches within one path segment, except that a trailing `/*` means the whole folder at any depth, the folder itself included (`/ext/*` covers `/ext` and `/ext/api/widget/123.js`). There is deliberately no `**` and no help text on the page (both the user's call, 2026-10-27: `**` only confused); `normalize` folds any run of stars into one. They are
matched by the reverse proxy, not the portal (`tunnelForPath` in its `auth_exceptions.go`).
`AuthExceptions` (`domain/`, alongside `DnsLabelValidator`/`RedirectUrlValidator`) owns tidying and
validation: rows without an address are dropped, and rejected are a pattern that isn't rooted at `/`,
one over 200 characters, one containing a space or control character, the same one twice, and `/` or
`/*`, which would hide the server's real method in the list of exceptions. Capped at 20 entries so
one Server can't bloat every agent's tunnel poll.

`WebAuthMigration` turns the older `authExemptPaths` (a list of open patterns) into exceptions that
are Not protected, in servers.json as well as in an older configuration export.

**Migrating an existing install**: `WebAuthMigration` rewrites the legacy `ssoProtected` boolean
into `authMethod` (`true` → `SSO`, `false` → `NONE`, preserving behaviour exactly rather than
applying the new-Server default -- a server deliberately left open must keep working for its
non-browser clients). It runs from `ServerStore`'s `@PostConstruct`, so before `TunnelReconciler`
and before any read, and unattended: a production upgrade is a `docker compose pull` plus `up -d`
with no operator step. This is not optional cleanup -- `ServerStore`'s mapper leaves
FAIL_ON_UNKNOWN_PROPERTIES enabled, so until it runs, servers.json cannot be read at all, fatally,
on every path. It copies the file to a timestamped `.bak-` beside itself first, which is also the
rollback path (a migrated file is unreadable by the previous image). `BackupService.readManifest`
applies the same transform to an uploaded export, which is why `BackupManifest.CURRENT_VERSION` was
*not* bumped -- a bump makes the version check reject older exports, when the goal is to keep
importing them.

Terminal's and Remote Desktop's tunnels each live on an internal, never-shown FQDN under the
*primary* domain (`allow-external-tcp: false`, see `selfieproxy-reverseproxy/CLAUDE.md`'s "Core
types" section) -- there's no Domain/public-port concept for them at all. That hidden FQDN's
subdomain is a derived, collision-free label (`HiddenTunnelFqdnAssigner`/`HiddenTunnelLabel`) built
from the Server's own FQDN plus a fixed suffix -- `-terminal` / `-remotedesktop` -- rather than the
homelab-side port number the way it briefly used to be: the reverseproxy agent's tunnel-lifecycle
logs print every tunnel's FQDN unconditionally (no debug gate), and these FQDNs get real,
publicly-logged Certificate Transparency entries too, so embedding the port (e.g. `...-3389....`)
would leak which service a homelab is running to anyone who can read either. Port Forwarding's
hidden FQDN keeps its numeric suffix (the public port itself) instead, since that port is already
meant to be public and the number is what keeps multiple entries on the same Server distinct from
each other.

### Connecting to a Server's Terminal or Remote Desktop

The Servers list's Terminal/Remote desktop columns show a **Connect** button whenever that
protocol is enabled on the row's Server, opening `https://console.<domain>/connect/<hidden fqdn>`
in a new tab -- a live browser session served by the separate `selfieproxy-remote-console` service
(Apache Guacamole, consumed unmodified -- see `THIRD-PARTY-NOTICES.md`), paired with the
`selfieproxy-guacd` container. If no credential has ever been stored for that protocol on that
Server (left blank when adding/enabling, or arrived via a configuration import -- imports never
carry a password, see "Backup and restore" below), Connect instead opens a portal page
(`ConsoleConnectController`) prompting for one; submitting it encrypts and saves the credential
(`NetworkServiceCredentialCipher`, AES-256-GCM, key self-provisioned into
`data/selfieproxy/network-service-secret-key` the first time it's needed, same idiom as
`selfieproxy-identity-provider`'s `sso-signing-key.pem`) and proceeds straight into the session --
every later Connect skips that prompt. `selfieproxy-remote-console` only ever reads
`servers.json`/that key (shared `/data` volume) at connect time, never writes either --
credential entry always goes through the portal, keeping a single writer for the whole file.

Every Server's Web protocol is always end-to-end encrypted with no user-facing choice about it --
see the "Login" section above for why, and for the two alternate connectivity modes this used to
expose through a since-removed "Advanced settings" picker.

Button panel: Cancel (returns to the list, no changes), OK (add/update), Remove (edit only, red
background/white text, asks for confirmation in an overlay first).

Validation (`ServerController.validate`): before adding, check the subdomain isn't already taken on
the chosen domain (case-insensitive) -- checked against both live boringproxy tunnels *and* every
other stored Server, since a Server with no Web protocol never registers a live tunnel at its own
fqdn (see "Homelabs" above), so the tunnel-list check alone can't catch two such Servers sharing the
same subdomain+domain; without the second check, saving the newer one would silently overwrite the
older one in ServerStore rather than being rejected. A blank subdomain is only valid when Web is
enabled -- required otherwise, both server-side here and client-side (`edit-server.js`'s
`updateSubdomainRequirement`, toggled on the Web checkbox's `change` event same as the field
visibility it already reacts to). At least one protocol must be enabled. Every port field
(Web/Terminal/Remote Desktop's homelab-side port, Port Forwarding's homelab-side and public ports)
must be 1-65535. Port Forwarding additionally requires: no more than 8 entries; each entry's
homelab-side port unique across this Server's own forwarded ports; each entry's public port not
reserved (<=1023, system services), unique across this Server's own forwarded ports, and unique
across every exposed port on this entire Selfie Proxy instance (one physical server, one port
namespace) -- checked against live boringproxy tunnels, excluding this Server's own previous
Port Forwarding FQDNs so editing an entry never collides with the tunnel it's about to replace.
`proxylistener`/`selfieproxy`/`auth`/`console` (or their env overrides,
`REVERSE_PROXY_LISTENER_SUBDOMAIN`/`SELFPROXY_ADMIN_DOMAIN`/`SELFPROXY_AUTH_DOMAIN`/
`SELFPROXY_CONSOLE_DOMAIN`) are reserved and cannot be used for a user's own Servers -- but only
when the primary domain is selected, since those reserved subdomains are hardcoded to the primary
domain alone (`docker-compose.yaml`); the same label under any other registered domain is a
perfectly ordinary, unreserved Server. Updating a Server diffs each protocol's (and each Port
Forwarding entry's) desired tunnel against what's already live (`ServerController.syncTunnels`) --
an unchanged protocol/entry is left completely alone, a removed one is deleted, an added or changed
one is deleted-then-recreated after a 2-second wait (no in-place tunnel update); only one 2-second
wait total is paid per save no matter how many protocols/entries actually changed.

## Local websites

Static sites Selfie Proxy hosts itself, entirely independent of the Homelab/Server concept —
no user-run address behind them, no Homelab to pick, just a domain. See root `CLAUDE.md` for the
`selfieproxy-local-websites`/`selfieproxy-localsites-agent` infrastructure behind this feature;
this section is the portal-side UI behavior.

- Two default Local Websites are created automatically the first time the portal ever starts
  (`LocalWebsiteDemoBootstrap`): a "Local website demo" content site at `www.PRIMARY_DOMAIN`,
  populated from `local-website-demo.zip` -- a single classpath resource the build zips up from
  `src/main/resources/local-website-demo/` (see `pom.xml`), so the demo content ships inside the
  portal's own Docker image with no separate download step -- and a redirect from the bare
  `PRIMARY_DOMAIN` to it. Like the default homelab (see "Agents" above), each is a one-time,
  independently-tracked bootstrap: deleting the demo content site does not bring it back on a
  later restart, deleting the redirect does not bring *it* back either, and deleting one has no
  effect on whether the other still exists. Because the bundled zip is baked into the jar at
  build time, a *fresh* install (no `local-website-demo-bootstrapped` marker yet) always gets
  whatever demo content shipped in the image it's running; an *existing* install upgrading to a
  newer image tag does not get its already-bootstrapped `www` site's content touched, so an
  admin's own edits to it are never silently overwritten by an image upgrade.
- While the demo content site is still present and unmodified, the list page shows a `.notice`
  banner (`LocalWebsiteDemoStatus`, visually distinct from the `.warning` cert-pending banner above
  -- a friendly heads-up, not a problem to act on) naming the demo site and, if it too is still
  unmodified, the apex redirect, saying both are safe to delete or replace. "Still unmodified" is a
  plain `LocalWebsite.demo()` boolean -- `LocalWebsiteDemoBootstrap` sets it true when it creates
  the site, `LocalWebsiteController` clears it the instant a ZIP is uploaded to it or the redirect
  target/mode is actually changed (this also covers the export/`manifest.json`'s own `demo` field,
  since `BackupService.buildManifest` serializes the stored records as-is); a rename or a domain
  rename (`DomainsController`) alone carries it forward unchanged, since neither touches the
  content/target itself, and a configuration import (`BackupService`) always forces it false
  regardless of what the export said, since "demo" is a single-server, single-bootstrap concept that must never follow an
  export onto a different server. This is a cheap field read on every list-page load, not a
  filesystem comparison -- editing the content directory directly (e.g. via `docker exec`, see
  below) isn't a documented user workflow, so it isn't accounted for and won't clear the flag. The
  banner independently stops mentioning the redirect the moment that's been repointed or removed,
  via its own separate (also flag-free) check against the redirect's stored target.
- The nav has a "Local websites" tab next to Servers. The list page shows every site's domain
  (opens in a new tab, with a warning icon if its chosen domain was since removed from the Domains
  page -- same treatment as the Servers page), an Edit button, and a Download button (streams
  the content directory as a ZIP, see `StaticSiteProvisioner.writeZip`) -- with the same
  sortable-column-headers and domain-filter treatment as the Servers page above.
- Adding one: a subdomain-label text field plus a dropdown of every registered domain, same
  ordering/labeling as a Server's domain dropdown -- composes `<subdomain>.<chosen domain>`.
  The label is optional, same as a Server's Subdomain field -- leaving it blank serves the
  site at the bare domain itself. Exactly like a Server, there's no way to point a Local
  Website at a domain that isn't registered on the Domains page first -- if a user needs one on a
  domain Selfie Proxy doesn't already know about, they register that domain there first, then add
  the website as a subdomain (or the bare domain) of it.
- Renaming one: change the subdomain and/or domain on the edit page. The tunnel is recreated under
  the new FQDN and the site's files are moved to the new folder — nothing is lost.
- Uploading a ZIP (add or edit page): replaces the site's entire content directory --
  `StaticSiteProvisioner.replaceContents` extracts the upload into a staging directory first and
  only swaps it in (a same-filesystem directory rename) once extraction fully succeeds, so a bad
  upload never touches the existing files. The edit page shows a warning that this is destructive;
  the add page doesn't, since there's nothing to lose there.
- Removing one: takes it off the internet (tunnel and NGINX config deleted) and permanently
  deletes its content directory from the server -- destructive, cannot be undone. Adding the same
  domain again later starts from an empty folder.
- Files live at `data/selfieproxy/sites/<domain>/` on the server, owned by the portal container's
  user — copy files in as root, or via `docker exec selfieproxy-portal`.
- **One warning** on the list page (`LocalWebsiteController.list`), recomputed live on every page
  load, no caching: a cert-pending banner (mirrors the Servers page's own, but scoped to This
  Server's tunnels instead of excluding them, since every Local Website tunnel belongs to the hidden
  "This Server" homelab) shown whenever boringproxy is still retrying Let's Encrypt for a site
  (self-signed cert served in the meantime -- expected and fine, not itself a bug). There's no
  separate DNS-mismatch check here -- a Local Website's domain is always a registered one, so its
  DNS correctness is already tracked centrally on the Domains settings page instead (see "Domains"
  above), exactly like a Server.
- **Type: Serve website files (default) or Redirect to another address** (`LocalWebsite.redirectTo`,
  blank/null for the default content mode, same "presence implies special mode" idiom the domain/
  subdomain fields already use for apex). Redirect mode has `StaticSiteProvisioner` write an NGINX
  `return 301 <redirectTo>$request_uri;` block instead of `root`/`index` -- the tunnel, cert, and
  domain machinery are identical to content mode, only the generated server block differs. The
  primary use case is a bare/apex domain redirecting to its own `www.` subdomain (e.g.
  `nordicsnerd.com` → `https://www.nordicsnerd.com`), but the target can be any registered or
  external domain. The target must be a bare `scheme://host` with no path/query/fragment
  (`RedirectUrlValidator`) -- NGINX appends the visited path onto it verbatim via `$request_uri`,
  so allowing a path in the target would make that concatenation ambiguous; this is meant to point
  a whole domain elsewhere, not rewrite individual URLs. A site can't be set to redirect to itself.
  Switching an existing site from content to redirect mode leaves its uploaded content directory
  untouched on disk (nothing to lose if switched back later) but hides the Download button and
  ZIP-upload field while in redirect mode, since there's nothing to download or replace. The target
  is picked either from a dropdown of every currently deployed Server exposing a Web protocol and other Local
  Website (`LocalWebsiteController.redirectTargets` -- excludes the site being edited itself, and
  any Server with no Web protocol enabled, since those have no public web address to redirect to) or typed as a
  custom address -- the two share one underlying `redirectTo` value, so which UI mode was used to
  set it doesn't change how it's stored or applied.

## Backup and restore

**Value to the user**: back up their configuration, or move it to another Selfie Proxy server.
Everything below is how that's done -- a single ZIP covering every Homelab, Server, and Local
Website (including each site's actual files), and an import wizard that reviews what's new versus
what already exists, item by item, before anything is applied.

User groups are exported with their ids (`BackupManifest.userGroups`, `BackupUser.groups`, `WebConfig.groups`). An
import matches them by id, then by name, else creates them (`/internal/user-groups-import`), and translates the
ids in the imported users and servers. A partial import brings in only the groups the chosen items use; "Replace
all" removes the current groups and imports all of them. An export from before user groups (null) leaves an
existing user's groups as they are; its servers are for the admin only.

OIDC clients (`BackupManifest.programs`) are always included, with their id and the hash of their client secret, so they keep working after any
restore. The secret for showing is treated like a Server's credentials: only in an automatic copy, encrypted to the agent key. "Replace all"
replaces all programs; any other import only adds the ones that aren't there yet, by id or client ID, and never changes one. Their user groups
come along, and their group ids are translated, as are the clients of the imported servers (`mapOidcClient`). A server whose client isn't
there gets none, which means the ordinary Selfie Proxy login, never an open server. `BackupUser.id` is in the export too, since programs know users by it.

"Backup configuration" and "Restore configuration" are two separate pages, each its own entry in
the topbar's Settings menu (not a nav tab) -- exporting and importing are different enough
workflows (one reads live state, the other stages an upload and steps through a picker) that they
don't share a page anymore, even though they share most of their underlying selection machinery.
The menu and page titles say "Backup configuration"/"Restore configuration"; the texts on the pages still say export and import, as do their URLs
(`/export-configuration`, `/import-configuration`); the Java types underneath keep the shorter
"backup"/"restore" naming (`BackupService`/`BackupController`, `RestoreSelection`/`RestoreResult`)
-- see the "Login" section's note on this split. Together the two pages cover every Homelab,
Server, and Local Website (config *and* its actual
content files) -- usable both for disaster recovery on the same server and for moving to a brand
new one. Each Server/Local Website already carries its own domain (`Server.domain()`/
`LocalWebsite.domain()`, see "Domains" above), so it flows into `manifest.json` for free; a restore
onto a different server doesn't assume the two servers share the same domain -- see the Servers/
Local Websites wizard steps' per-item domain picker below. `BackupService` does the work;
`BackupController` is the thin web layer for both pages.

- **Export configuration page** (`GET /export-configuration`): three flat checkbox lists over
  *live* server state, in a fixed order -- Homelabs, then Servers (each entry showing its own
  Homelab name, since Servers aren't nested/grouped under one), then Local Websites -- all pre-checked,
  plus "Select All"/"Select None" buttons above the lists (`backup.js`, targeting every checkbox
  under `#backup-form` at once). Submitting the form (`GET /export-configuration/download`, a plain
  query-string GET since it only reads state) streams a ZIP containing only what's checked:
  `BackupService.buildManifest` builds the full picture from live state, `BackupService.filterManifest`
  narrows it down to the submitted selection before it's serialized and zipped.
- **What's included** in a selected item: Homelab names; each selected Server's full settings
  (the same stored record `ServerController` itself edits, read directly from
  `ServerStore`) -- including every enabled protocol's own settings, and, for Terminal/Remote
  Desktop, their username, but never their stored credential (see below); each selected Local Website's settings
  (`LocalWebsiteStore`) plus its content directory, zipped under `local-websites/<fqdn>/` alongside
  a root-level `manifest.json` describing everything else. `manifest.json` is pretty-printed
  (Jackson `INDENT_OUTPUT`) since it's meant to be readable/hand-editable before an import, not
  just machine-consumed. A few single global settings are **always** included and applied, unconditionally --
  no checkbox, no wizard step, the same treatment `sourcePrimaryDomain`/`createdAt` already get,
  since a single global setting has no "pick some, not others" selection concept: the
  SSH console's font size/font family/color theme (`selfieproxy-remote-console`'s `TerminalSettingsStore`, mirrored
  read/write here as `domain/TerminalSettings.java`/`TerminalSettingsStore.java`,
  `manifest.terminalSettings`) -- restoring it overwrites the target server's current setting. All login pages
  (`manifest.loginPages`, images under `login-pages/`) are always included and imported too: one with the name, or
  else the id, of an existing login page replaces it, and the ids in the imported servers are translated
  (`BackupService.importLoginPages`). "Replace all" removes the current ones first.
  So are the languages the admin added (`manifest.loginLanguages`, `BackupService.importLoginLanguages`), one that
  exists being overwritten. Those that are part of Selfie Proxy are never in an export and ignored in an import.
- **What's deliberately excluded, always**: a Homelab's secret (its boringproxy access token) is
  never exported. Importing a Homelab that doesn't already exist on the target server always mints
  it a **brand-new** secret -- the import wizard's Homelabs step warns about this per item (only
  for the ones flagged New, see below), and the operator must re-paste the new secret into that
  homelab's `.env` afterward. In a *manual* export (the Export configuration page), a Server's
  Terminal/Remote Desktop encrypted credentials are never exported either (`Server.withoutSecrets`, `BackupService.buildManifest`) -- they're encrypted
  with a key that never leaves this server (`NetworkServiceCredentialCipher`), so exported
  ciphertext would be undecryptable elsewhere; importing a Server with Terminal and/or Remote
  Desktop enabled lands each in the same "no credential stored yet" state as freshly enabling one
  with a blank password, prompting for it on the first Connect (see "Servers" above). A Web
  protocol's Basic password / token is excluded on the same grounds (`WebConfig.withoutSecret`),
  but unlike Terminal/Remote Desktop there's no connect-time prompt to recover it -- an imported
  Server set to Basic or token authentication keeps the method and needs its credential re-entered
  on its edit page before that gate can pass anyone. (A homelab agent's automatic copy is the one
  exception for credentials, see "Automatic copies in homelabs" below.) Also excluded:
  `selfieproxy-identity-provider`'s admin account and RSA signing key -- a configuration export
  must never be able to grant login access to a different server, so import never touches
  server-local auth material, only goes through the same `BoringProxyClient` REST calls the rest
  of the portal already uses.
- **Import configuration page** (`GET /import-configuration`): two radio options plus the ZIP file
  input and "Continue", subtitle "Upload an exported configuration ZIP." (the agent key is asked for
  on its own page afterward, only for an agent copy, see "Automatic copies in homelabs"; the
  `mode` param is carried through that page). **Import and merge** (`mode=merge`, default) is the
  review wizard described below. **Restore from backup** (`mode=replace`, added 2026-12-13) skips
  the wizard: after the optional key page it shows a confirmation page (`restore-replace.html`,
  counts per category, "This cannot be undone", red Restore button, please-wait overlay), then
  `BackupService.replaceAll` removes the current configuration (`removeCurrentConfiguration`:
  every Server and Local Website with its tunnels and site files, every registered domain, every
  non-admin User, and every homelab *not* in the ZIP -- homelabs that are in the ZIP are kept, so
  their secrets and connected agents keep working; This Server and the admin are never touched)
  and imports everything in the ZIP at its original domains (missing ones are added). Both modes
  redirect to the Homelabs page (`/homelabs`, the user's call 2026-12-13 -- not back to the upload
  page), where the `importResult` flash attribute opens a dialog (`agents.html`'s
  `#import-result-overlay`, OK closes it via `agents.js`) with the counts, added domains, failures,
  and, only when `homelabsRestored > 0` (homelabs the import created, each with a brand-new
  secret -- existing ones keep theirs), a warning that those secrets were renewed for security
  reasons, so each agent's `docker-compose.yaml` needs the new secret and a restart. Text on these pages is kept minimal by the user's request.
  For the merge wizard (plus any
  errors/result flashed back from the flow below). Uploading a ZIP (`POST
  /import-configuration/stage`) extracts it into a staging directory and validates `manifest.json`
  before anything live is touched, then redirects into a review wizard (`BackupController`'s
  `homelabsStep`/`serversStep`/`localWebsitesStep`/`overviewStep`, templates
  `restore-homelabs.html`/`restore-servers.html`/`restore-local-websites.html`/
  `restore-overview.html`): Homelabs, then Servers (the exposed-servers step -- user-facing
  copy says "Servers"/"servers" throughout, never "exposed server(s)"; the Java
  identifiers/JSON fields stay `servers` etc., this is display wording only), then Local
  Websites, then Overview -- except a category step is skipped entirely when the staged export has
  nothing in that category (`BackupController.firstStep`/`nextStep`/`previousStep`, checked
  against `manifest.homelabs()`/`servers()`/`localWebsites()` being empty), so the wizard's
  total step count and which category is effectively "first" both vary with what's actually in the
  ZIP -- an export with only Servers goes straight from upload to the Servers step,
  skipping Homelabs, and each step's "Step N of ..." label (`BackupController.stepNumber`/
  `totalSteps`) reflects the actual count, not a hardcoded 5. Each step's subtitle names the
  action, not just the category -- "Select the homelabs to import" / "Select which servers to
  import" / "Select which local websites to import" -- and the source domain/created-at from the
  manifest isn't shown per step at all, it's informational only and adds noise to a page the admin
  will click through repeatedly. Each surviving category step lists every item from the staged
  manifest for that category with a checkbox (checked by default, the user's call 2026-12-13 -- the
  common case is importing everything) and a
  New/Existing status badge computed against live state (`BackupService.diffManifest`, against
  `boringProxyClient.listAgents()`/`ServerStore.find`/`LocalWebsiteStore.find`; this badge is
  computed against the ZIP's own domain and doesn't live-update if the domain picker below is
  changed, an accepted minor simplification). The Servers step and the Local Websites step
  also show a per-item domain `<select>` (same ordering/labeling as
  the Add Server page's -- primary domain first, then every other registered domain
  alphabetically, then any of the ZIP's domains this server lacks as "(will be added)") defaulting
  to the ZIP's own domain, registered or not (`BackupController.targetDomainsForServers`/
  `targetDomainsForSites`; see "Domains are added automatically" below) -- this is what
  lets a restore land on a domain other than the one the export was originally taken from. Each
  step's chosen domains are carried forward to the next as `domain__<fqdn>` hidden fields (the
  wizard's stateless carry-forward idiom, extended one step further), plus a Select
  All/Select None button pair above the list (`restore-wizard.js`, mirrors the export page's own
  `backup.js` pattern, scoped to that step's own `#wizard-form`) -- the Homelabs and Servers
  steps show their list plain with no box around it, the Local Websites step still wraps its list
  in a fieldset. None of the category steps show a warning next to New/Existing items -- that's
  reserved entirely for the Overview step, which summarizes everything actually selected (a
  category section is omitted entirely, not shown empty, when nothing was picked in it) with the
  same New/Existing badges plus the actual contextual warning per item: a **New** Homelab warns
  it'll get a brand-new secret (see above); an **Existing** Server warns "This server
  configuration will be overwritten"; an **Existing** Local Website warns it'll be replaced -- New
  Servers/Local Websites and Existing Homelabs get no warning, since nothing unexpected
  happens to them. If nothing was selected in any category, the Overview step shows only "Nothing
  to import." in place of the category sections and the cannot-be-undone warning. The tunnel
  delete-then-recreate mechanics an import actually performs are deliberately not mentioned in any
  wizard copy -- too technical for this audience (see "Product principles" above). Each step's
  selection carries forward statelessly via GET query params/hidden fields (no server-side
  session) as the admin clicks Next; Previous reconstructs the prior surviving step's upstream
  selections from those same params, though a step's own checkboxes reset to checked on a fresh
  render rather than preserving exact prior state -- an accepted simplification, since the common
  path is upload-then-review-forward, not repeated back-and-forth. Only one file can be staged at a
  time, so on whichever category step ends up effectively first (`previousUrl == null`), Previous
  is rendered as a submit button targeting the same `cancel-form` every step already has for
  Cancel, rather than being hidden -- clicking it abandons the current staged file (same effect as
  Cancel) and returns to the upload step so the admin can pick a different ZIP. The Overview step's
  final warning (when something was actually selected) is that importing cannot be undone.
  Clicking Finish shows an "Importing, please wait..." spinner overlay (`restore-wizard.js`). Every
  tunnel an import creates goes through `BoringProxyClient.createTunnelCertInBackground` (`POST
  /tunnels?cert=background`, the user's call 2026-12-13): boringproxy answers at once and gets the
  certificate in the background, so an import never waits on the CA -- certificate warnings for the
  first seconds/minutes are accepted. The 2s teardown wait only runs when a tunnel was actually
  deleted (`deleteTunnelIgnoringMissing` returns whether it was), so a restore onto a fresh server
  doesn't wait at all. Applying (`POST
  /import-configuration/{stagingId}/apply`, fed by the Overview step's hidden fields) saves every
  selected Server's record first, then deletes the old tunnels of all of them with one 2s wait, then
  creates the tunnels (skipping any already live, eg. made by `TunnelRepairService` meanwhile) --
  so the Servers list shows every imported Server at once instead of filling in one by one while
  the import is still running; a failed tunnel is reported but the record stays, and
  `TunnelRepairService` recreates it later. Each Local Website still recreates its tunnel
  (the same delete-then-recreate-with-a-2s-wait pattern an ordinary edit already uses, just applied
  in bulk -- brief downtime for that homelab's users) at whichever domain its picker step chose
  (`BackupService.doApplyRestore` substitutes the ZIP's own domain with the picked one before
  building the tunnel request -- a Local Website's content directory, staged under the ZIP's
  *original* domain, is restored to the *new* one if they differ) and creates each selected new
  Homelab with a fresh secret; existing Homelabs are left untouched. A failure importing one item is
  recorded and never aborts the rest of the import. The staging directory is removed once the import completes
  or is cancelled (`POST /import-configuration/{stagingId}/cancel`, available from every wizard
  step); completing goes to `/homelabs` with the result dialog, cancelling back to `/import-configuration`.
- **Download filename**: `selfieproxy-config-export-<domain>-<timestamp>.zip`, where the timestamp
  reflects the *browser's* local timezone, not the server's -- `backup.js` reads
  `Intl.DateTimeFormat().resolvedOptions().timeZone` and fills a hidden `tz` field on the export
  page's form with it, which `BackupController` validates as a real zone id before use (falling
  back to UTC otherwise). The same resolved zone is reused for the manifest's own `createdAt`
  field (millisecond precision, ISO-8601 with UTC offset and zone id, e.g.
  `2026-07-19T14:32:10.123+02:00[Europe/Amsterdam]`) -- both are the browser's local time, not the
  server's.

- **Users step** (`restore-users.html`, after Homelabs): non-admin Users from `manifest.users`,
  New/Existing against `IdentityProviderClient.listUsers()`. Skipped when the ZIP has none.
  Importing an Existing user replaces their password hash (the Overview step warns).
  `InternalUsersController`'s `users-import` refuses the admin's username and any hash that is
  neither bcrypt nor a readable Keycloak `legacyPasswordHash`.
- **Domains are added automatically**: the Servers/Local Websites steps' per-item domain picker
  defaults to the item's *original* domain even when this server doesn't have it, listed as
  "`<domain>` (will be added)" (`BackupController.missingDomains`); the Overview step lists
  `BackupService.domainsToAdd`, and `doApplyRestore`'s `addMissingDomains` saves each to
  `DomainStore` before anything else. The manifest has no domain list of its own -- the domains
  to add are derived from the chosen items' target domains.

### Automatic copies in homelabs

The disaster-recovery path (operator procedure: root `README.md`, "Backup and restore"). Every external homelab agent
started with `-daily-backup-time` and a `/backups` volume downloads the full export once a day at that time (UTC) through boringproxy, which forwards to
`InternalBackupController`'s `GET /internal/configuration-export?recipient=<age1...>&agent=<name>`
-- authenticated by the `X-Selfieproxy-Internal-Token` header (the same ephemeral internal REST
token `InternalTokenProvider` reads, compared in constant time, re-read once on mismatch since
boringproxy regenerates it on every restart), excluded from `SessionInterceptor`
(`config/WebConfig.java`), refused for the hidden This Server agent, and never reachable from the
public portal domain (boringproxy 404s `/internal*` there). `BackupService.writeAgentBackup` builds
the everything-selected manifest in UTC, but instead of stripping credentials it decrypts each
(`NetworkServiceCredentialCipher`) and re-encrypts it to the agent's public key
(`AgentKeyCrypto.encrypt`, age X25519 via the `jagged` library -- the agent side is Go's
`filippo.io/age`), stored as `"age:" + base64`, and sets `manifest.credentialsKeyId` (`k` + first
6 hex of sha256 of the `age1...` string).

Local website files are left out of an agent copy unless the agent runs with
`-backup-local-websites` or it is the agent's very first copy (empty folder) (`InternalBackupController`'s `localWebsites` param,
`writeAgentBackup(out, recipient, includeLocalWebsiteFiles)`); the sites' settings are always in
it. On import, `restoreLocalWebsiteContent` skips any site whose files aren't in the ZIP, so an
existing site keeps its content and a new one starts empty. A browser export always includes them.

On import, the upload page takes only the ZIP. `stageRestore(zip)` keeps `age:` values staged
as-is; when the manifest has `credentialsKeyId` (an agent copy -- a browser export never does),
`stage` redirects to `restore-agent-key.html` (`/import-configuration/{id}/agent-key`, not counted
in "Step N of M"): one key-file input (no paste field) and Skip. Its page text stays minimal by the
user's request -- no notes or explanations. `unlockCredentials` decrypts every `age:` value once
and re-encrypts it with *this* server's cipher as `"local:" + ciphertext` (key never stored); a
wrong key is refused. Skipping imports everything else, Users included (their bcrypt or Keycloak hashes need
no key). `rebuildForDomain` unwraps `local:` values
(`unstageCredential`) and drops anything else. The Overview step shows Restored / Needs to be
entered again per protected protocol (`BackupController.credentialStatuses`).
`BackupManifest.users`/`credentialsKeyId` are optional fields, so `CURRENT_VERSION` stayed 5.

TLS certificates (added 2026-12-13, so a restore doesn't wait on the CA for every domain --
boringproxy's tunnel create blocks on `manageSync`, 5-20 s per domain): `writeAgentBackup` fetches
boringproxy's `GET /rest/certificates` (`BoringProxyClient.exportCertificates`, storage key ->
base64, every `certificates/<issuer>/<domain>/*` file, private keys included, ACME accounts never)
and stores it age-encrypted to the agent key as a separate `certificates.age` ZIP entry (not in the
manifest). Only agent copies carry it -- a browser export has no key to encrypt with. If fetching
fails the copy is made without it (logged warning). `unlockCredentials` decrypts it and rewrites it
as `certificates.staged` (this server's cipher; any such entry in an uploaded ZIP is deleted at
stage time). `doApplyRestore` then, before deleting/creating any tunnel, POSTs to
`/rest/certificates` only the files whose domain is one of the tunnels it's about to create (every
imported Server's tunnel plans + port forwarding plans + each Local Website's target fqdn) --
boringproxy stores only files it doesn't already have, so a newer certificate is never replaced.
boringproxy's background certificate job then loads each from storage with no CA call. Skipping the agent key means no
certificates. A domain moved by the domain picker simply has no matching certificate. The old ACME
account is deliberately not copied (certmagic would switch to it as the most recently written
account); certificates from it renew via `cert_events.go`'s ARI self-heal.

Status: `HomelabCopiesService` reads boringproxy's `GET /rest/configuration-copies` (in-memory
per-agent reports, refreshed hourly by each agent -- empty for up to an hour after a reverseproxy
restart) into the Export page's "Automatic copies in homelabs" table, with a page warning when
reports exist but none is from the last 48 hours (a notice instead when nothing has reported), and
an "Off" status for a homelab that has never reported (copies not turned on), "Waiting for the first
copy" for one that reported but has no copy yet (normally brief -- the agent makes its first copy as
soon as it starts, and the 48-hour page warning only counts homelabs with a copy), and
a warning sign beside the homelab's name on the Homelabs list (`AgentListItem.backupProblem`,
page render only, not the 2-second status refresh).

## Mapping to the boringproxy data model

This portal is built on a forked BoringProxy (`selfieproxy-reverseproxy/`), enhanced with
WebSocket support, a REST API, client connections without certificates, and `ssh-ed25519` instead
of `ssh-rsa` (required by current OpenSSL, and more secure). The portal's own concepts map onto
boringproxy's like this — user-facing text must use the left-hand terms, never the right-hand
ones:

| Portal concept | BoringProxy concept |
|---|---|
| Homelab | Agent |
| Server | Tunnel(s) |

Unlike Homelab/Agent, a Server doesn't map onto exactly one Tunnel: each protocol a Server has
enabled (Web, Terminal, Remote Desktop) becomes its own Tunnel, and Port Forwarding becomes one
more Tunnel per forwarded port (up to 8) -- so a single Server can correspond to anywhere from one
to eleven live Tunnels at once (`TunnelMapper.tunnelPlans`/`portForwardingTunnelPlans`,
`ServerController.syncTunnels`). For each: the Domain is the FQDN (the Server's own public FQDN for
Web and Port Forwarding, a derived hidden FQDN under the primary domain for Terminal/Remote
Desktop -- see "Servers" above), the Agent Name is the Homelab's name, the Client Address/Port are
the homelab-side host/IP and port, and TLS termination is always `MANAGED` for Web, passthrough
(`AllowExternalTcp`) for Port Forwarding. Integration happens through the forked BoringProxy's REST
API — changes are written to its database and tunnels take effect immediately (`BoringProxyClient`).

### Keeping the two in sync

`ServerStore`/`LocalWebsiteStore` are the source of truth; boringproxy's tunnel set is derived
state, and the two can drift because every mutation path here is a non-transactional
delete-then-recreate (`ServerController.syncTunnels`, `DomainsController.renameDomain`,
`BackupService.restore`, `TunnelReconciler` itself). If the recreate half fails -- a full disk
breaking boringproxy's `authorized_keys` write, `Tunnel port already in use` from
`randomOpenPort` colliding with a live tunnel, `Tunnel domain already in use` -- the record
survives while its tunnel is gone, which takes the Server off the internet with nothing in the UI
saying so. Two mechanisms close that:

- `TunnelReconciler` (`ApplicationReadyEvent`) deletes every tunnel boringproxy has and rebuilds
  the full desired set, so orphans and stale settings can't survive a restart.
- `TunnelRepairService` is add-only: it creates any desired-but-absent tunnel and never deletes or
  touches an existing one. It runs the recreate half of the reconciliation above, on a 60s
  `@Scheduled` sweep (`@EnableScheduling` on `AdminPortalApplication`), and on a Server's own edit
  page. The sweep only creates a tunnel that was *also* missing on the previous sweep -- that
  two-pass rule is what makes locking unnecessary, since an ordinary edit's delete-recreate window
  is seconds and can never span two sweeps.

Both go through `TunnelRepairService.createServerTunnels`, which writes the new
boringproxy-assigned port back into `servers.json` whenever a Terminal/Remote Desktop tunnel is
recreated -- `selfieproxy-remote-console` dials the recorded `exposedPort`, so recreating those
tunnels without persisting the new one silently breaks the browser console.

Reads must tolerate a missing tunnel rather than assume one: `BoringProxyClient.getTunnelOrNull`
(boringproxy answers a missing tunnel with 404 on GET) and `deleteTunnelIfPresent` (400, message
`Tunnel doesn't exist`, on DELETE) exist for that, and the Servers/dashboard status column reports
a Web-enabled Server with no tunnel as not routed instead of showing it green.

## Implementation conventions

- Spring 4 / Java, with JavaScript for the frontend. No Lombok — use modern Java (records, etc.)
  instead.
- Maven project, Java 25.
- Do not use HTTP GET for state-changing actions — it triggers the browser's "send information
  again?" prompt on refresh/back-navigation.
