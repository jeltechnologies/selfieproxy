package online.selfieproxy.portal.domain;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * An authentication method of its own for certain addresses of a Server, instead of the Server's.
 * It replaces that one completely: nothing is inherited, the user groups included.
 *
 * @param path a URL path pattern, see {@link AuthExceptions}; the other components are as in {@link WebConfig}
 */
public record AuthException(
		String path,
		WebAuthMethod authMethod,
		String basicUsername,
		String basicPassword,
		String tokenHeaderName,
		String tokenValue,
		List<String> groups,
		String loginPageId,
		String loginPageName,
		String oidcClientId) implements WebAuth {

	/** An exception that leaves the addresses open. */
	public static AuthException open(String path) {
		return new AuthException(path, WebAuthMethod.NONE, null, null, null, null, null, null, null, null);
	}

	/** SSO rather than NONE without a method: never open by mistake. */
	@Override
	public WebAuthMethod authMethodOrDefault() {
		return authMethod == null ? WebAuthMethod.SSO : authMethod;
	}

	@Override
	public List<String> groupsOrEmpty() {
		return groups == null ? List.of() : groups;
	}

	AuthException mapSecrets(UnaryOperator<String> transform) {
		return new AuthException(path, authMethod, basicUsername, transform.apply(basicPassword), tokenHeaderName,
				transform.apply(tokenValue), groups, loginPageId, loginPageName, oidcClientId);
	}

	AuthException mapUserGroups(UnaryOperator<List<String>> transform) {
		return new AuthException(path, authMethod, basicUsername, basicPassword, tokenHeaderName, tokenValue,
				groups == null ? null : transform.apply(groups), loginPageId, loginPageName, oidcClientId);
	}

	AuthException mapLoginPages(UnaryOperator<String> transform) {
		return new AuthException(path, authMethod, basicUsername, basicPassword, tokenHeaderName, tokenValue, groups,
				loginPageId == null ? null : transform.apply(loginPageId), loginPageName, oidcClientId);
	}

	AuthException mapOidcClient(UnaryOperator<String> transform) {
		return new AuthException(path, authMethod, basicUsername, basicPassword, tokenHeaderName, tokenValue, groups, loginPageId, loginPageName,
				oidcClientId == null ? null : transform.apply(oidcClientId));
	}
}
