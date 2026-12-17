package online.selfieproxy.identityprovider.domain;

import java.time.Instant;

/**
 * One entry of a password in one browser, and everything derived from it: carried from the login
 * form through the authorization code into the ID token, and kept with every refresh token issued
 * for it. id is what ties those together, so logging out ends all of them. passwordFingerprint
 * identifies the password hash the login was checked against, see IdpSessionService.
 */
public record Login(String id, String username, boolean admin, String passwordFingerprint,
		Instant authenticatedAt, boolean rememberMe) {
}
