package online.selfieproxy.identityprovider.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A non-admin login: can authenticate against any exposed server protected with single sign on, never the portal -- see UserStore.
 * username is the only key, and the token's sub; there is no separate id. A user can also log in with email.
 * disabled: may not log in, and every login it had was ended when it was set. Absent in records written before it
 * existed, which binds to false. lastLoginAt: the last time the password was typed, null if never.
 * legacyPasswordHash: a password hash imported from Keycloak (see LegacyPasswordVerifier and
 * LegacyMigrationImporter), with passwordHash null until the first login replaces it with bcrypt.
 * attributes: free names and values, each a top-level claim in the ID token (see TokenController). Never null.
 * Everything optional is left out of the file when empty.
 *
 * To change a user, use the with... methods, so that a field added later isn't lost.
 */
public record User(String username, String passwordHash, boolean disabled, Instant lastLoginAt,
		@JsonInclude(JsonInclude.Include.NON_NULL) String legacyPasswordHash,
		@JsonInclude(JsonInclude.Include.NON_NULL) String firstName,
		@JsonInclude(JsonInclude.Include.NON_NULL) String lastName,
		@JsonInclude(JsonInclude.Include.NON_NULL) String email,
		@JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Object> attributes) {

	public User {
		attributes = attributes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
	}

	public User(String username, String passwordHash, boolean disabled, Instant lastLoginAt, String legacyPasswordHash) {
		this(username, passwordHash, disabled, lastLoginAt, legacyPasswordHash, null, null, null, null);
	}

	public User(String username, String passwordHash) {
		this(username, passwordHash, false, null, null);
	}

	public boolean hasLegacyPassword() {
		return legacyPasswordHash != null;
	}

	public User withUsername(String newUsername) {
		return new User(newUsername, passwordHash, disabled, lastLoginAt, legacyPasswordHash, firstName, lastName, email, attributes);
	}

	/** Exactly one of the two is set: a bcrypt hash, or a hash imported from Keycloak. */
	public User withCredentials(String newPasswordHash, String newLegacyPasswordHash) {
		return new User(username, newPasswordHash, disabled, lastLoginAt, newLegacyPasswordHash, firstName, lastName, email, attributes);
	}

	public User withDisabled(boolean newDisabled) {
		return new User(username, passwordHash, newDisabled, lastLoginAt, legacyPasswordHash, firstName, lastName, email, attributes);
	}

	public User withLastLoginAt(Instant at) {
		return new User(username, passwordHash, disabled, at, legacyPasswordHash, firstName, lastName, email, attributes);
	}

	public User withProfile(String newFirstName, String newLastName, String newEmail, Map<String, Object> newAttributes) {
		return new User(username, passwordHash, disabled, lastLoginAt, legacyPasswordHash, newFirstName, newLastName, newEmail, newAttributes);
	}
}
