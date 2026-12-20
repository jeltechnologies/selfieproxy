package online.selfieproxy.portal.domain;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A non-admin User as carried in a configuration export -- the bcrypt hash, never a plain password. See BackupManifest.users.
 * disabled is absent in exports made before it existed, which reads as false. legacyPasswordHash: a user imported
 * from Keycloak who hasn't logged in yet carries their Keycloak hash here instead, with passwordHash null, so they
 * can still log in after a restore. Left out when null.
 */
public record BackupUser(String username, String passwordHash, boolean disabled,
		@JsonInclude(JsonInclude.Include.NON_NULL) String legacyPasswordHash) {

	public BackupUser(String username, String passwordHash, boolean disabled) {
		this(username, passwordHash, disabled, null);
	}

	public BackupUser(String username, String passwordHash) {
		this(username, passwordHash, false);
	}
}
