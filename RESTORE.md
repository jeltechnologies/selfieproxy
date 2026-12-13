# Restoring Selfie Proxy on a new server

Use this when your Selfie Proxy server stops working.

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
