# Selfie Proxy

Selfie Proxy provides a simplified, selfhosting solution for accessing home labs behind NAT/CGNAT, creating HTTPS subdomains via a small internet-facing server rather than complex configurations. It avoids unnecessary enterprise features like load balancing and auditing, focusing instead on ease of use for self-hosters. See it in action at [www.selfieproxy.net](https://www.selfieproxy.net).

## Features

- Admin portal to manage every exposed server and website.
- Automatic, auto-renewing HTTPS certificates.
- Login with Single Sign On protecting your servers.
- Login page in 67 languages.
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

## Backup and restore

Backups are made automatically. Every day, each homelab agent saves a complete copy of your
Selfie Proxy configuration in your own homelab, in the `selfieproxy-backups` folder next to the
agent's `docker-compose.yaml`.

### Manual backup

A backup can also be made at any time, for example before a big change:

1. In the admin portal, open Settings > Export configuration.
2. Under **Export now**, choose what to include. Everything is selected by default.
3. Click **Export Configuration** and keep the downloaded ZIP in a safe place.

To use it, open Settings > Import configuration and upload the ZIP.

A manual backup leaves out the passwords and tokens that were filled in on the Servers page, such
as the password of an SSH or Remote Desktop connection. After importing it on a new server, fill
them in again there. The automatic backups do contain them, encrypted.

Each homelab that is new on that server gets a new secret, which you then update on the homelab.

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
6. **Import.** Open Settings > Import configuration. Choose **Restore from backup**, upload the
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
update on that homelab. The passwords and tokens that were filled in on the Servers page,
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
Installation instructions, step 4). The admin portal's Domains page only tracks the domains you've added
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
