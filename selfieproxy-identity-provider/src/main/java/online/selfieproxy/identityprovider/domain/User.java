package online.selfieproxy.identityprovider.domain;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A non-admin login: can authenticate against any exposed server protected with single sign on, never the portal -- see UserStore.
 * disabled: may not log in, and every login it had was ended when it was set. Absent in records written before it
 * existed, which binds to false. lastLoginAt: the last time the password was typed, null if never.
 * legacyPasswordHash: a password hash imported from Keycloak (see LegacyPasswordVerifier and
 * LegacyMigrationImporter), with passwordHash null until the first login replaces it with bcrypt.
 * Left out of the file when null.
 */
public record User(String username, String passwordHash, boolean disabled, Instant lastLoginAt,
		@JsonInclude(JsonInclude.Include.NON_NULL) String legacyPasswordHash) {

	public User(String username, String passwordHash, boolean disabled, Instant lastLoginAt) {
		this(username, passwordHash, disabled, lastLoginAt, null);
	}

	public User(String username, String passwordHash) {
		this(username, passwordHash, false, null);
	}

	public boolean hasLegacyPassword() {
		return legacyPasswordHash != null;
	}
}
