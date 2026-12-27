package online.selfieproxy.portal.domain;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * An Application's Web protocol settings -- present only when Web is enabled. The underlying
 * tunnel always lives at the Application's own subdomain+domain (see Server.fqdn()); there's
 * no separate hidden FQDN to track here, unlike Terminal/RemoteDesktop/PortForwarding.
 *
 * @param protocol        how the agent reaches the homelab backend (never how the internet reaches Selfie Proxy -- that's always HTTPS)
 * @param port            the homelab-side port
 * @param authMethod      which of the four gates protects this Server, never null once stored -- see {@link WebAuthMigration} for how pre-existing records acquired one
 * @param basicUsername   Basic username, null unless authMethod is {@link WebAuthMethod#BASIC}
 * @param basicPassword   Basic password, encrypted with NetworkServiceCredentialCipher exactly like a Terminal/RemoteDesktop secret
 * @param tokenHeaderName the only header the API key is accepted in, null for the usual ones -- see {@link WebAuth#customTokenHeader}
 * @param tokenValue      the API key itself, encrypted at rest alongside basicPassword
 * @param authExceptions  addresses with an authentication method of their own, null or empty meaning "no exceptions"
 * @param groups          ids of the user groups that may use this Server under {@link WebAuthMethod#SSO}, null or empty meaning only the admin -- see {@link #groupsOrEmpty()}
 * @param loginPageId     the LoginPage shown under {@link WebAuthMethod#SSO}, null or one that no longer exists meaning the Default login page -- read from servers.json by selfieproxy-identity-provider's LoginPages, never sent to boringproxy
 * @param loginPageName   the Server's name on the login page ("Welcome to ..."), null meaning its subdomain (or its domain without one) -- used like loginPageId
 * @param oidcClientId    the internal id of the OIDC client this Server is, under {@link WebAuthMethod#SSO}: the client's user groups then decide who gets in instead of groups, and a JWT for it is accepted too. Null meaning no OIDC. Also read by LoginPages. Empty only while validating a form without a choice
 */
public record WebConfig(
		Protocol protocol,
		int port,
		WebAuthMethod authMethod,
		String basicUsername,
		String basicPassword,
		String tokenHeaderName,
		String tokenValue,
		List<AuthException> authExceptions,
		List<String> groups,
		String loginPageId,
		String loginPageName,
		String oidcClientId) implements WebAuth {

	public static final int LOGIN_PAGE_NAME_MAX_LENGTH = 100;

	public WebConfig(Protocol protocol, int port, WebAuthMethod authMethod, String basicUsername, String basicPassword,
			String tokenHeaderName, String tokenValue, List<AuthException> authExceptions) {
		this(protocol, port, authMethod, basicUsername, basicPassword, tokenHeaderName, tokenValue, authExceptions, null, null, null, null);
	}

	/**
	 * Empty means that only the admin gets in, never everyone. Like the exceptions, kept when another
	 * authentication method is selected, which doesn't use them.
	 */
	@Override
	public List<String> groupsOrEmpty() {
		return groups == null ? List.of() : groups;
	}

	/** Same settings with the user groups passed through transform, those of the exceptions too. */
	public WebConfig mapUserGroups(UnaryOperator<List<String>> transform) {
		return new WebConfig(protocol, port, authMethod, basicUsername, basicPassword, tokenHeaderName, tokenValue,
				mapExceptions(exception -> exception.mapUserGroups(transform)),
				groups == null ? null : transform.apply(groups), loginPageId, loginPageName, oidcClientId);
	}

	/** Same settings with the id of the login page passed through transform, those of the exceptions too. Null is the Default one. */
	public WebConfig mapLoginPages(UnaryOperator<String> transform) {
		return new WebConfig(protocol, port, authMethod, basicUsername, basicPassword, tokenHeaderName, tokenValue,
				mapExceptions(exception -> exception.mapLoginPages(transform)), groups,
				loginPageId == null ? null : transform.apply(loginPageId), loginPageName, oidcClientId);
	}

	/** Same settings with the id of the OIDC client passed through transform, those of the exceptions too. Null means the ordinary Selfie Proxy login, never an open Server. */
	public WebConfig mapOidcClient(UnaryOperator<String> transform) {
		return new WebConfig(protocol, port, authMethod, basicUsername, basicPassword, tokenHeaderName, tokenValue,
				mapExceptions(exception -> exception.mapOidcClient(transform)), groups,
				loginPageId, loginPageName, oidcClientId == null ? null : transform.apply(oidcClientId));
	}

	private List<AuthException> mapExceptions(UnaryOperator<AuthException> transform) {
		return authExceptions == null ? null : authExceptions.stream().map(transform).toList();
	}

	/**
	 * Records written before authMethod existed are migrated on read (see {@link WebAuthMigration}),
	 * so a null here means a record built in memory rather than one loaded from disk -- treat it as
	 * the same default a new Server gets.
	 */
	@Override
	public WebAuthMethod authMethodOrDefault() {
		return authMethod == null ? WebAuthMethod.SSO : authMethod;
	}

	/** The Server's own authentication and that of its exceptions, as far as they use the Selfie Proxy login. */
	public List<WebAuth> ssoLogins() {
		return Stream.concat(Stream.of((WebAuth) this), authExceptionsOrEmpty().stream())
				.filter(auth -> auth.authMethodOrDefault() == WebAuthMethod.SSO)
				.toList();
	}

	/** Kept when the admin selects another method for the Server: they don't depend on it. */
	public List<AuthException> authExceptionsOrEmpty() {
		return authExceptions == null ? List.of() : authExceptions;
	}

	/** Same settings with every credential passed through transform, those of the exceptions too -- see Server.mapSecrets. */
	public WebConfig mapSecrets(UnaryOperator<String> transform) {
		return new WebConfig(protocol, port, authMethod, basicUsername, transform.apply(basicPassword), tokenHeaderName,
				transform.apply(tokenValue), mapExceptions(exception -> exception.mapSecrets(transform)), groups, loginPageId, loginPageName, oidcClientId);
	}
}
