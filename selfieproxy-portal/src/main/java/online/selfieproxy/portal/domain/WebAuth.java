package online.selfieproxy.portal.domain;

import java.util.List;

/**
 * An authentication method with its settings: that of a Server's Web protocol ({@link WebConfig}) or
 * that of an exception for certain addresses ({@link AuthException}). Both offer exactly the same.
 */
public interface WebAuth {

	WebAuthMethod authMethodOrDefault();

	String basicUsername();

	/** Encrypted, see NetworkServiceCredentialCipher. */
	String basicPassword();

	/** Null except for one chosen before API keys had fixed headers, see {@link #customTokenHeader}. */
	String tokenHeaderName();

	/** The only header the API key is accepted in, null when it is accepted in both X-API-Key and Authorization. */
	default String customTokenHeader() {
		return customTokenHeader(tokenHeaderName());
	}

	static String customTokenHeader(String name) {
		return name == null || name.isBlank() || name.equalsIgnoreCase("X-API-Key") || name.equalsIgnoreCase("Authorization")
				? null : name;
	}

	/** Encrypted, see NetworkServiceCredentialCipher. */
	String tokenValue();

	List<String> groupsOrEmpty();

	String loginPageId();

	String loginPageName();

	/** The internal id of an OIDC client, null without. */
	String oidcClientId();

	default boolean usesOidc() {
		return authMethodOrDefault() == WebAuthMethod.SSO && oidcClientId() != null;
	}
}
