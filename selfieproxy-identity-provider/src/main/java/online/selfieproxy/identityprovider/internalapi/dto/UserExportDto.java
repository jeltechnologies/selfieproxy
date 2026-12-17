package online.selfieproxy.identityprovider.internalapi.dto;

/**
 * One non-admin User as carried in a configuration export -- the bcrypt hash, never a plain
 * password, so an imported user keeps logging in with the password they already had. Only ever
 * exchanged with selfieproxy-portal's BackupService over the internal API. disabled is absent in exports
 * made before it existed, which binds to false.
 */
public record UserExportDto(String username, String passwordHash, boolean disabled) {
}
