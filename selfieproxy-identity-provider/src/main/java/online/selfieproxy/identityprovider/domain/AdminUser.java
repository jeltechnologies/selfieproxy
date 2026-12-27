package online.selfieproxy.identityprovider.domain;

import java.time.Instant;

/**
 * Selfie Proxy's single persisted admin credential record -- see AdminUserStore. lastLoginAt and id: as User's.
 * To change it, use the with... methods, so that a field added later isn't lost.
 */
public record AdminUser(String username, String passwordHash, boolean mustChangePassword, Instant lastLoginAt, String id) {

	/** Saved without an id, it keeps the one already stored. */
	public AdminUser(String username, String passwordHash, boolean mustChangePassword) {
		this(username, passwordHash, mustChangePassword, null, null);
	}

	public AdminUser withLogin(String newUsername, String newPasswordHash) {
		return new AdminUser(newUsername, newPasswordHash, mustChangePassword, lastLoginAt, id);
	}

	public AdminUser withLastLoginAt(Instant at) {
		return new AdminUser(username, passwordHash, mustChangePassword, at, id);
	}

	public AdminUser withId(String newId) {
		return new AdminUser(username, passwordHash, mustChangePassword, lastLoginAt, newId);
	}
}
