package online.selfieproxy.portal.identityprovider.dto;

/** Mirrors selfieproxy-identity-provider's own UserExportDto -- a non-admin User with their bcrypt hash. */
public record UserExportDto(String username, String passwordHash, boolean disabled) {
}
