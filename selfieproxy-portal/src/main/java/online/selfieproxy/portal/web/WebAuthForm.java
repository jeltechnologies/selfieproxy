package online.selfieproxy.portal.web;

import java.util.List;

import online.selfieproxy.portal.domain.WebAuthMethod;

/**
 * An authentication method as submitted by edit-server.html, for the server itself (webAuth) or an
 * exception (webAuthExceptions, the only one with a path). basicPassword and tokenValue are blank to
 * keep the stored one; originalPath, what the path was before editing, tells which one that is.
 * groups holds the ids of the user groups ticked. loginPageId is empty for the Default login page,
 * loginPageName for the server's subdomain. oidcClientId is only used with oidcEnabled.
 */
public record WebAuthForm(
		String path,
		String originalPath,
		WebAuthMethod method,
		String basicUsername,
		String basicPassword,
		String tokenHeaderName,
		String tokenValue,
		List<String> groups,
		String loginPageId,
		String loginPageName,
		Boolean oidcEnabled,
		String oidcClientId) {
}
