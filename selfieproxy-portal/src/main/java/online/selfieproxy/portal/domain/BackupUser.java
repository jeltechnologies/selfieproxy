package online.selfieproxy.portal.domain;

/** A non-admin User as carried in a configuration export -- the bcrypt hash, never a plain password. See BackupManifest.users. */
public record BackupUser(String username, String passwordHash) {
}
