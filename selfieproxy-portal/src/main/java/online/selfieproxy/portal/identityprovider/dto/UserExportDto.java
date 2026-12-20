package online.selfieproxy.portal.identityprovider.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Mirrors selfieproxy-identity-provider's own UserExportDto -- a non-admin User with their bcrypt hash,
 * or, for a user imported from Keycloak who hasn't logged in yet, their Keycloak hash instead.
 */
public record UserExportDto(String username, String passwordHash, boolean disabled,
		@JsonInclude(JsonInclude.Include.NON_NULL) String legacyPasswordHash) {

	public UserExportDto(String username, String passwordHash, boolean disabled) {
		this(username, passwordHash, disabled, null);
	}
}
