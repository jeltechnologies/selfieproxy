# Restoring Selfie Proxy on a new server

Use this when your Selfie Proxy server stops working and you want to bring its configuration
back on a new server, for example a VM at another cloud provider.

## What you need

Every homelab agent run with `-daily-backup-time` and a `selfieproxy-backups` folder (both in the
command from How to connect on the homelab's page) saves a copy of the server's configuration
there once a day, at that time (UTC). You need two files from that folder:

- The newest `selfieproxy-config-export-<domain>-<date>-k<id>.zip`. It holds your homelabs,
  servers, local websites (with their files), users, domains and settings.
- `selfieproxy-agent.key`. It unlocks the passwords and tokens of your servers inside the ZIP.
  Without it everything else is still imported, and you enter those passwords again.

The `k<id>` at the end of the ZIP's name tells you which agent key it needs. The key file's
`# public key:` line belongs to the same key. If the key was ever replaced, older ZIPs need the
older key from your password manager.

**Collect both files before you change anything on the homelab.** Reconfiguring the agent does
not delete them, but it's easy to lose track of them once you start.

The old server's admin password, agent secrets and identity provider signing key are never in
a copy. The new server gets its own.

## Before a disaster: lower your DNS TTL

Restoring means pointing your domain to a new IP address. With a TTL of a day, some visitors keep
reaching the old address for a day. Set the TTL of `PRIMARY_DOMAIN`, `*.PRIMARY_DOMAIN` and any
other domain you added to 5 minutes (300 seconds) now, so a move takes effect quickly.

## Steps

1. **Keep the old server off.** If it comes back while the new one runs, both claim the same
   domains and homelabs fight over which one they connect to. Stop it, or make sure it can't
   start, before you continue.
2. **Change DNS.** Point `PRIMARY_DOMAIN` and `*.PRIMARY_DOMAIN` to the new server's public IP,
   and do the same for every other domain you used. Wait until the new address resolves.
3. **Start the new server** with the same `PRIMARY_DOMAIN` in `.env` as before, following the
   normal installation. Log in with the admin account from the new `.env`.
4. **Create each homelab with the same name as before.** On the Homelabs page, add each homelab
   (the default one may already exist). Each gets a new secret. Put the new secret in that
   homelab's `docker-compose.yaml` and restart its agent. The agent keeps its
   `selfieproxy-backups` folder and its key.
5. **Import the configuration.** Open Settings, then Import configuration. Upload the ZIP, and
   choose `selfieproxy-agent.key` as the agent key (or paste the `AGE-SECRET-KEY-1...` line).
   Then select what to import. Domains the new server doesn't know yet are added for you. The
   Overview step shows which passwords and tokens are restored.
6. **Check.** Open a few servers and local websites. Certificates are requested again on the
   new server, which can take a few minutes.

## After a restore

- **Change the passwords and tokens of your servers.** They were readable by anyone with the ZIP
  and the key, and the old server may not be under your control anymore. Change them on the
  homelab servers themselves, then on each server's edit page in Selfie Proxy.
- **Ask your users to change their passwords.** Their password hashes came along in the ZIP.
- Once the new server works, delete the old server, or at least its `data` folder.

## Keeping copies safe

- Keep a copy of `selfieproxy-agent.key` in your password manager. If it's lost, copies made with
  it can't restore passwords and tokens anymore (everything else still works).
- When you copy backups elsewhere, copy only the ZIP files, never the key alongside them.
- The agent keeps the newest copy of each day for a week, then of each week for six months, then
  of each month for six more months, and deletes copies older than a year. Change this with the
  agent flags `-backup-keep-daily`, `-backup-keep-weekly` and `-backup-keep-monthly`.
- The Export configuration page in Selfie Proxy shows, per homelab, when its newest copy was made
  and whether something is wrong. The Homelabs page shows a warning sign next to a homelab whose
  copies have a problem.
