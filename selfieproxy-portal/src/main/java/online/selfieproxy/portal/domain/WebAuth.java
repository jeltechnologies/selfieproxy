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

	String tokenHeaderName();

	/** Encrypted, see NetworkServiceCredentialCipher. */
	String tokenValue();

	List<String> groupsOrEmpty();

	String loginPageId();

	String loginPageName();
}
