package online.selfieproxy.portal.domain;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Selfie Proxy's own model of a published Application. One Application can simultaneously expose
 * up to 4 protocols -- Web, Terminal, Remote Desktop, and Port Forwarding -- each present here as
 * its own nullable config record, each becoming its own independent boringproxy tunnel (see
 * TunnelMapper). Deliberately avoids BoringProxy's own vocabulary (Client/Tunnel) in field names,
 * per selfieproxy-portal/CLAUDE.md.
 *
 * @param subdomain      the Application's own Selfie Proxy identifier -- the label suffixed with
 *                       {@link #domain} to form the FQDN, or blank/null to expose it at the bare domain
 *                       itself (apex). Always present, regardless of which protocols are enabled.
 * @param domain         which registered domain (the primary domain or a secondary one, see DomainService)
 *                       this Application is exposed on -- also the domain Port Forwarding's own hidden
 *                       tunnel lives under, since it's a public passthrough tunnel
 * @param homelabName    one Homelab, shared by every protocol this Application has enabled
 * @param host           the homelab-side host/IP, shared by every protocol this Application has enabled
 * @param web            Web (HTTP/HTTPS) settings, or null if Web isn't enabled
 * @param terminal       Terminal (SSH) settings, or null if Terminal isn't enabled
 * @param remoteDesktop  Remote Desktop (RDP/VNC) settings, or null if Remote Desktop isn't enabled
 * @param portForwarding up to 8 Port Forwarding (TCP) entries, one per forwarded port -- never a
 *                       port range, each is its own independent boringproxy tunnel; null or empty
 *                       means Port Forwarding isn't enabled
 */
public record Server(
		String subdomain,
		String domain,
		String homelabName,
		String host,
		WebConfig web,
		TerminalConfig terminal,
		RemoteDesktopConfig remoteDesktop,
		List<PortForwardingConfig> portForwarding) {

	public String fqdn() {
		return subdomain == null || subdomain.isBlank() ? domain : subdomain + "." + domain;
	}

	public boolean hasWeb() {
		return web != null;
	}

	public boolean hasTerminal() {
		return terminal != null;
	}

	public boolean hasRemoteDesktop() {
		return remoteDesktop != null;
	}

	public boolean hasPortForwarding() {
		return portForwarding != null && !portForwarding.isEmpty();
	}

	/**
	 * Why this Server is open to the internet without protection, or null if it is secure -- the
	 * shield icon on the Servers list. Terminal and Remote Desktop never count against it: they are
	 * only reachable through the remote console, which is always behind single sign on. Not named
	 * like a getter, so Jackson doesn't write it to servers.json.
	 */
	public String securityWarning() {
		boolean openWeb = hasWeb() && web.authMethodOrDefault() == WebAuthMethod.NONE;
		if (openWeb && hasPortForwarding()) {
			return "Security warning: the web is open to the internet without protection, and port forwarding is used";
		}
		if (openWeb) {
			return "Security warning: the web is open to the internet without protection";
		}
		return hasPortForwarding() ? "Security warning: port forwarding is used" : null;
	}

	/** The host plus every enabled protocol's Homelab server port, eg. "192.168.1.22:443,22" -- for the Servers list. */
	public String homelabAddress() {
		Set<Integer> ports = new LinkedHashSet<>();
		if (hasWeb()) {
			ports.add(web.port());
		}
		if (hasTerminal()) {
			ports.add(terminal.port());
		}
		if (hasRemoteDesktop()) {
			ports.add(remoteDesktop.port());
		}
		if (hasPortForwarding()) {
			portForwarding.forEach(entry -> ports.add(entry.targetPort()));
		}
		if (ports.isEmpty()) {
			return host;
		}
		return host + ":" + ports.stream().map(String::valueOf).collect(Collectors.joining(","));
	}

	/** Same record with terminal's exposedPort replaced -- see ServerController.syncTunnels. */
	public Server withTerminalExposedPort(Integer newExposedPort) {
		return new Server(subdomain, domain, homelabName, host, web,
				terminal.withExposedPort(newExposedPort), remoteDesktop, portForwarding);
	}

	/** Same record with remoteDesktop's exposedPort replaced -- see ServerController.syncTunnels. */
	public Server withRemoteDesktopExposedPort(Integer newExposedPort) {
		return new Server(subdomain, domain, homelabName, host, web,
				terminal, remoteDesktop.withExposedPort(newExposedPort), portForwarding);
	}

	/** Same record with terminal's credential replaced -- used when a credential is entered on first Connect. */
	public Server withTerminalCredential(String newEncryptedSecret) {
		return new Server(subdomain, domain, homelabName, host, web,
				terminal.withEncryptedSecret(newEncryptedSecret), remoteDesktop, portForwarding);
	}

	/** Same record with remoteDesktop's credential replaced -- used when a credential is entered on first Connect. */
	public Server withRemoteDesktopCredential(String newEncryptedSecret) {
		return new Server(subdomain, domain, homelabName, host, web,
				terminal, remoteDesktop.withEncryptedSecret(newEncryptedSecret), portForwarding);
	}

	/** Same record with the user groups of Web passed through transform; unchanged without Web. */
	public Server mapUserGroups(UnaryOperator<List<String>> transform) {
		return web == null ? this
				: new Server(subdomain, domain, homelabName, host, web.mapUserGroups(transform), terminal, remoteDesktop, portForwarding);
	}

	/** Same record with the login pages of Web passed through transform, null meaning the Default one; unchanged without Web. */
	public Server mapLoginPages(UnaryOperator<String> transform) {
		return web == null ? this
				: new Server(subdomain, domain, homelabName, host, web.mapLoginPages(transform), terminal, remoteDesktop, portForwarding);
	}

	/** Same record with the OIDC client of Web passed through transform; unchanged without Web. */
	public Server mapOidcClient(UnaryOperator<String> transform) {
		return web == null ? this
				: new Server(subdomain, domain, homelabName, host, web.mapOidcClient(transform), terminal, remoteDesktop, portForwarding);
	}

	/** Same record with every credential slot cleared -- used when building a configuration export (see BackupService). */
	public Server withoutSecrets() {
		return mapSecrets(secret -> null);
	}

	/**
	 * Same record with every credential slot (Web Basic password / token, Terminal and Remote
	 * Desktop secret) passed through transform -- how BackupService re-encrypts them for a homelab
	 * agent's key on export, and back to this server's own key on import. transform is never called
	 * for an empty slot.
	 */
	public Server mapSecrets(UnaryOperator<String> transform) {
		UnaryOperator<String> nullSafe = secret -> secret == null || secret.isEmpty() ? null : transform.apply(secret);
		return new Server(subdomain, domain, homelabName, host,
				web == null ? null : web.mapSecrets(nullSafe),
				terminal == null ? null : terminal.withEncryptedSecret(nullSafe.apply(terminal.encryptedSecret())),
				remoteDesktop == null ? null : remoteDesktop.withEncryptedSecret(nullSafe.apply(remoteDesktop.encryptedSecret())),
				portForwarding);
	}
}
