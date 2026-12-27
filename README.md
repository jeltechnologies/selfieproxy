# Selfie Proxy

Selfie Proxy provides a simplified, selfhosting solution for accessing home labs behind NAT/CGNAT, creating HTTPS subdomains via a small internet-facing server rather than complex configurations. It avoids unnecessary enterprise features like load balancing and auditing, focusing instead on ease of use for self-hosters. See it in action at [www.selfieproxy.net](https://www.selfieproxy.net).

## Features

- Admin portal to manage every exposed server and website.
- Automatic, auto-renewing HTTPS certificates.
- Login with Single Sign On protecting your servers.
- Login page in 67 languages.
- Other software can use the same login (OpenID Connect), for example Camunda 8 or your own websites.
- Static website hosting under your own domain/subdomain.
- Remote Desktop and SSH terminal access to your homelab machines, right in your browser —
  no VPN, no separate RDP/VNC/SSH client to install or configure.
- Light and dark mode for its user interfaces.
- Daily automatic backups of your configuration, kept safe in your own homelab.
- Installed within 15 minutes through single Docker command.

## Why

Homelabs typically operate on a home internet network that can't be reached from the outside. 

Internet service providers introduced CGNAT, which creates a protective barrier, stopping hackers and malicious bots from scanning, targeting, or accessing home gadgets. While CGNAT is a good thing for normal consumers, it brings problems for homelabs because classic port forwarding does not work anymore.

Tools like Cloudflare Tunnel, Pangolin, Tailscale, and NetBird solve this, but they require real networking knowledge to configure. With many options and configurations, it takes many clicks to get things working. As a self-hoster, you don't need all these options. 

Most of these mentioned tools are built for enterprise use cases. They hide basic functions like backup and restore, terminal access, and remote desktop behind paid enterprise licenses.

Selfie Proxy is designed for people selfhosting for a hobby. It includes the essential security that homelabs actually need, while deliberately skipping enterprise bloat to keep things lightweight, zero-cost, and easy to run yourself.

Selfie Proxy deliberately lacks enterprise features that commercial alternatives provide:
- No high availability or load balancing.
- No auditing and enterprise compliance tooling.
- No dedicated support.

If your business requires these features, use a commercial product instead!

## Installation instructions

1. Purchase a domain name — cheap domains run around $10-15/year.

2. Rent a small VPS with a public IPv4 address, Linux, and Docker (~$5/month tier is enough —
   e.g. Hetzner, Vultr, DigitalOcean). On Ubuntu, install Docker with:

   ```bash
   curl -fsSL https://get.docker.com | sh
   ```

3. Have a machine at home capable of running Docker, to connect as a homelab agent.

4. Point DNS at your server — both the domain and a wildcard subdomain are required:

   ```
   example.com      A    <your server IP>
   *.example.com    A    <your server IP>
   ```

   A subdomain also works, e.g.:

   ```
   homelab.example.com      A    <your server IP>
   *.homelab.example.com    A    <your server IP>
   ```

5. Make sure ports 80, 443, and 22 are reachable — Let's Encrypt needs 80/443 reachable to
   issue certificates, and homelab agents dial 22 for their SSH tunnel. If the server has no
   firewall active, this is already true and there's nothing to do. If it does (e.g. `ufw`),
   allow these three ports through it — don't enable a firewall solely to do this, since that
   also switches unrelated ports from open to blocked by default:

   ```bash
   sudo ufw allow 80/tcp
   sudo ufw allow 443/tcp
   sudo ufw allow 22/tcp
   ```

6. On the server, make a directory, then download the compose file and env template:

   ```bash
   mkdir selfieproxy
   cd selfieproxy
   curl -O https://raw.githubusercontent.com/jeltechnologies/selfieproxy/main/docker-compose.yaml
   curl -o .env https://raw.githubusercontent.com/jeltechnologies/selfieproxy/main/.env.example
   ```

7. Edit `.env`:

   ```
   PRIMARY_DOMAIN=example.com
   ADMIN_PORTAL_USERNAME=admin
   ADMIN_PORTAL_BOOTSTRAP_PASSWORD=change-me
   ```

   `ADMIN_PORTAL_BOOTSTRAP_PASSWORD` is a one-time seed — you're forced to change it on
   first login, after which it's no longer used.

8. Start it:

   ```bash
   docker compose up -d
   ```

   If you receive the error `service "check-prerequisites" didn't complete successfully`,
   check the logs:

   ```bash
   docker compose logs check-prerequisites
   ```

   Most likely the DNS is not set correctly, for example:

   ```
   ERROR: example.com resolves to 203.0.113.10, expected 198.51.100.20. Please fix the DNS records of example.com before starting Selfie Proxy.
   ```

   It may take time before DNS changes are applied. Once the DNS records point to your
   server, run `docker compose up -d` again.

9. Visit `selfieproxy.<your domain>`, log in with the credentials from step 7, and set a
   new password. The portal then walks you through connecting your first homelab and
   exposing your first server.

   > [!CAUTION]
   > There's no "forgot password" flow. Losing this password locks you out of the portal.

10. Enable port forwarding (optional). Port forwarding provides direct protocol access to the homelab. This comes with security risks and is therefore disabled by default. Only use port forwarding as a last resort, and only when you understand networking. You do not need port forwarding for SSH and Remote Desktop access to your homelab.

    Port forwarding needs firewall rules and a change in the SSH configuration.

    ### Firewall rules for port forwarding

    Open the port with `sudo ufw allow <port>/tcp`.

    ### SSH configuration for port forwarding

    Port forwarding requires the server's SSH configuration to allow `GatewayPorts clientspecified`.
    You can do this by adding a file to `/etc/ssh/sshd_config.d`, or by running the following convenience script:

    ```bash
    echo 'GatewayPorts clientspecified' | sudo tee /etc/ssh/sshd_config.d/00-selfieproxy.conf \
      && sudo sshd -t && { sudo systemctl restart ssh 2>/dev/null || sudo systemctl restart sshd; }
    sudo sshd -T | grep -i gatewayports
    ```

    To check the status:

    ```bash
    sudo sshd -T | grep -i gatewayports
    ```

    This should print `gatewayports clientspecified`.

## OIDC clients

Software that supports OpenID Connect (OIDC) can let its users log in with their Selfie Proxy account. In Selfie Proxy such software is
an OIDC client.

1. In the admin portal, edit the server of the software. Under Security, choose **Protected by Selfie Proxy login** and tick
   **Use OpenID Connect (OIDC)**.
2. Click **New** and choose the authentication flow:
   - **Authorization code with client secret. Most common for server-side web applications**: most software. It has a server of its own, which can keep a client secret.
   - **Authorization code with Proof Key for Code Exchange (PKCE), without client secret. Most common for mobile and JavaScript applications**: software that runs on a phone or only in the browser. It has no client secret.
   - **Client credentials. Most common for microservices and background jobs**: software without users, which logs in as itself or only receives tokens.
   - **Authorization code with client secret, and client credentials. Most common for server-side web applications that also run background jobs**: as the first, but the software also logs in as itself.
3. Fill in a client ID, and generate a client secret or enter an existing one.
4. Choose the login page and the name on it, and tick the user groups with access. Without a user group only the admin has access.
5. Check the redirect URIs. A new client allows every address in the primary domain. **Add** gives room for another one. `*.example.com` allows every subdomain of `example.com`, but not
   `example.com` itself. `https://shop.example.com/*` allows every page of one website. Exact addresses are safer.
6. Copy the client ID, the client secret and the addresses under **Connection URIs** into the software. Most software only needs the issuer or the
   discovery address.

All clients are listed under Settings > OpenID Connect clients. Clients for software without a server in Selfie Proxy are added there.

A server with a client that uses **Client credentials** only accepts valid JWTs, no logins of users.

Selfie Proxy only passes on requests to the server with a login of a user with access, or with a valid JWT for this client in the
`Authorization` header. All others get the login page, or status 401 if they don't come from a page that is opened in a browser. For
addresses that must work without a login, such as webhooks, add an exception "Not protected".

The access token of a user is only for the client that the user logged in to, which is its audience. The access token of a client that logs
in as itself (**Client credentials**) has every OIDC client as audience, so it can call all of them without any settings.

Tokens contain `preferred_username`, `name`, `email`, `groups` and every attribute of the user. The groups are also in
`realm_access.roles`, for software that was made for Keycloak.

### Camunda 8

Add these OIDC clients, each with a client ID of its own:

| Camunda part | Authentication flow | Redirect path |
|---|---|---|
| Orchestration cluster and connectors | Authorization code with client secret, and client credentials | `/sso-callback` |
| Management Identity | Authorization code with client secret | `/auth/login-callback` |
| Optimize | Authorization code with client secret | `/api/authentication/callback` |
| Web Modeler | Authorization code with Proof Key for Code Exchange (PKCE), without client secret | `/login-callback` |
| Web Modeler API | Client credentials | - |
| Console | Authorization code with Proof Key for Code Exchange (PKCE), without client secret | `/` |
| Each job worker | Client credentials | - |

In Camunda, set every audience to the client ID of that same part, the username claim and Management Identity's initial claim to
`preferred_username`, the client ID claim to `client_id` and the groups claim to `groups`. In Selfie Proxy, tick
**Use OpenID Connect (OIDC)** for Camunda's servers and select the client of that part. If several parts share an address,
add an exception for the path of each, with its own client. Add an exception "Not protected" for the
addresses of inbound webhooks. Use an ordinary user, because the admin has no email address.

This follows Camunda's 8.10 documentation and has not been tried with a complete installation yet. Parts of Camunda that pass on the token
of a user to another part, such as Web Modeler, do not work this way yet: that token is only for the part the user logged in to.

### Moving from Keycloak

1. Export the realm with its users, and save it as `data/selfieproxy/users-migrate.json`.
2. Restart the identity provider: `docker compose restart selfieproxy-identity-provider`. Users keep their password and their Keycloak id, and
   realm roles become user groups.
3. Add each program under OpenID Connect clients with the client ID and secret it had in Keycloak, and tick its user groups.
4. Change the addresses of Keycloak in the program to the ones shown there. Do this for one program at a time, with Keycloak still running.
5. Delete the export afterwards: it contains password hashes.

## Backup and restore

Backups are made automatically. Every day, each homelab agent saves a complete copy of your
Selfie Proxy configuration in your own homelab, in the `selfieproxy-backups` folder next to the
agent's `docker-compose.yaml`.

### Manual backup

A backup can also be made at any time, for example before a big change:

1. In the admin portal, open Settings > Backup configuration.
2. Under **Export now**, choose what to include. Everything is selected by default.
3. Click **Export Configuration** and keep the downloaded ZIP in a safe place.

To import the backup on a new server:

1. Open Settings > Restore configuration and upload the ZIP.
2. On the Servers page, fill in the passwords and API keys of your servers again. OIDC clients keep working with their
   client secret, but it can no longer be shown.
3. Put the new secret of each homelab in its `docker-compose.yaml` and restart the agent.

### Restore on a new server

If your Selfie Proxy server stops working, restore the newest automatic backup on a new server:

1. **Get the backup files.** In your homelab's `selfieproxy-backups` folder, copy the newest
   `backup-configuration-...zip` and `selfieproxy-agent.key`.
2. **Turn off the old server**, if it still runs.
3. **Point your domains to the new server.** Update the DNS of `PRIMARY_DOMAIN`,
   `*.PRIMARY_DOMAIN` and any other domain you used.
4. **Install Selfie Proxy on the new server** with the same `PRIMARY_DOMAIN`, and log in.
5. **Reconnect each homelab.** On the Homelabs page, add each homelab with the same name as
   before. Put its new secret in the homelab's `docker-compose.yaml` and restart the agent.
6. **Import.** Open Settings > Restore configuration. Choose **Restore from backup**, upload the
   ZIP, then choose `selfieproxy-agent.key` and click Restore.

## FAQ

**Is this free?** Yes, MIT-licensed, no restrictions on hobby or commercial use — see
[License](#license). For business-critical use cases, we recommend using supported enterprise products instead.

**Is this secure?** The homelab-to-server tunnel is encrypted, the server is under your own
control, every exposed server gets HTTPS automatically, and the admin portal (optionally any
server) sits behind login. Repeated failed login attempts are throttled with an increasing
delay, capped at 15 minutes, so password-guessing scripts get slower with every attempt
without ever locking a legitimate user out for longer than that. It's open source.

**macOS/Windows?** The homelab agent runs fine on macOS/Windows, in Docker's default bridge
mode. Use an IP address rather than a hostname when adding the homelab, because Docker's
bridge networking on those platforms has no local DNS support. Also remove `network_mode: host`
from the agent `docker-compose.yaml` snippet the Agents page generates, or the container won't
start. The server has no such flexibility: it requires `network_mode: host`, so it must run on Linux.

**Can I point Selfie Proxy at an NGINX reverse proxy already running in my homelab?** No —
point it directly at the server (HTTP, or HTTPS with a self-signed cert). Connecting
straight to the server is what lets Selfie Proxy manage certificates and auth for it;
forwarding through another reverse proxy breaks both.

**What's in a backup?** Your homelabs, servers, static websites, settings and users. The
passwords of users are backed up too, so they can log in as before after a restore. The admin
password and the homelab secrets are not backed up, for security reasons: you choose a new admin
password when you install the new server, and each homelab gets a new secret, which you then
update on that homelab. The passwords and API keys that were filled in on the Servers page,
such as the password of an SSH or Remote Desktop connection, are only in the automatic backups,
encrypted with a key that stays in your homelab.

**Are HTTPS certificates, including subdomains, handled automatically?** Yes. Every exposed
server, static website, and the domain itself gets a free, auto-renewing Let's Encrypt
certificate the moment you add it — no manual requests, no renewal reminders, and a
self-signed fallback keeps things working in the meantime if Let's Encrypt is ever rate-limited.

**Does the homelab agent need root access?** No. The agent container runs as a non-root user
(the Agents page's generated Docker command includes `--user 1000:1000`, or use your own
UID/GID) — confirmed working against a real homelab. Only the server needs root, to bind
low ports and manage the host's SSH.

**Is there a simple way to map a domain/subdomain to a port on my homelab machine?** Yes —
that's the Servers page. Pick a homelab, a domain/subdomain, and the local address/port; Selfie
Proxy creates the tunnel and certificate for you and proxies every connection to that domain.

**Does Selfie Proxy register my domain and point DNS at the server for me?** No. You buy and
manage the domain with any registrar you like, then point it at the server yourself (see
Installation instructions, step 4). The admin portal's Domain management page only tracks the domains you've added
and shows whether their DNS already resolves correctly — it doesn't create or change DNS
records on your behalf.

## Implementation

Selfie Proxy's reverse tunnel engine (`selfieproxy-reverseproxy`) is written in Go — lightweight
and fast. The admin portal, identity provider, and every other service are a larger system built
around that engine, all Selfie Proxy's own code.

Selfie Proxy includes:
- An admin portal aimed at home users, not networking experts.
- WebSocket support.
- Per-server authentication for exposed servers.
- Centralized agent ("client") management from the admin portal.
- Built-in single sign on login for the portal.
- Static website hosting.
- Browser-based Remote Desktop and SSH terminal access to homelab machines.
- Export/import configuration for every homelab, server, and static website.
- Daily configuration backups stored by the homelab agents, for disaster recovery.
- Ed25519 encryption between agent and server.
- A one-command Docker install.

## License

MIT — see [LICENSE](LICENSE).
