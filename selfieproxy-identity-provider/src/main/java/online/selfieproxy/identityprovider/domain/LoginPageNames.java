package online.selfieproxy.identityprovider.domain;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import online.selfieproxy.identityprovider.domain.AuthorizationService.PendingAuthorization;

/**
 * The name of the site someone is logging in to, for the heading of the login, change-password and
 * logged-out pages: what the admin entered on the server's edit page, or else the server's address.
 * Everything that isn't a server with the Selfie Proxy login (the portal, the console, an unknown
 * domain) is "Selfie Proxy".
 *
 * Read-only, partial view of servers.json (selfieproxy-portal owns writing it), read again on every
 * call so a new name shows immediately. The name always comes from that file and never from the
 * request, which anyone can make up. A missing or unreadable file must never block a login, so it
 * only costs the name.
 */
@Component
public class LoginPageNames {

	public static final String DEFAULT_NAME = "Selfie Proxy";

	private static final Logger log = LoggerFactory.getLogger(LoginPageNames.class);

	private final Path filePath;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.build();

	public LoginPageNames(@Value("${selfieproxy.servers-path}") String path) {
		this.filePath = Path.of(path);
	}

	/** pending may be null. */
	public String forAuthorization(PendingAuthorization pending) {
		return forDomain(pending == null ? null : pending.loginDomain());
	}

	public String forDomain(String domain) {
		if (domain == null || !Files.exists(filePath)) {
			return DEFAULT_NAME;
		}
		try {
			Map<String, NamedServer> servers = objectMapper.readValue(filePath.toFile(), new TypeReference<>() {
			});
			for (Map.Entry<String, NamedServer> entry : servers.entrySet()) {
				if (entry.getKey().equalsIgnoreCase(domain)) {
					return name(entry.getKey(), entry.getValue().web());
				}
			}
		} catch (Exception e) {
			log.warn("Failed to read {}, showing the default name on the login page", filePath, e);
		}
		return DEFAULT_NAME;
	}

	private static String name(String fqdn, NamedWeb web) {
		if (web == null || !"SSO".equals(web.authMethod())) {
			return DEFAULT_NAME;
		}
		return web.loginPageName() == null || web.loginPageName().isBlank() ? fqdn : web.loginPageName();
	}

	private record NamedServer(NamedWeb web) {
	}

	private record NamedWeb(String authMethod, String loginPageName) {
	}
}
