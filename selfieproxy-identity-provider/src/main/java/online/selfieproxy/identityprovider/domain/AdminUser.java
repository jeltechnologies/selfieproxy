package online.selfieproxy.identityprovider.domain;

import java.time.Instant;

/** Selfie Proxy's single persisted admin credential record -- see AdminUserStore. lastLoginAt: as User's. */
public record AdminUser(String username, String passwordHash, boolean mustChangePassword, Instant lastLoginAt) {

	public AdminUser(String username, String passwordHash, boolean mustChangePassword) {
		this(username, passwordHash, mustChangePassword, null);
	}
}
