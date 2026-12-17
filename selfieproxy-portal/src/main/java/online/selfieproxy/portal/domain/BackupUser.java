package online.selfieproxy.portal.domain;

/**
 * A non-admin User as carried in a configuration export -- the bcrypt hash, never a plain password. See BackupManifest.users.
 * disabled is absent in exports made before it existed, which reads as false.
 */
public record BackupUser(String username, String passwordHash, boolean disabled) {

	public BackupUser(String username, String passwordHash) {
		this(username, passwordHash, false);
	}
}
