package online.selfieproxy.portal.identityprovider.dto;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Mirrors selfieproxy-identity-provider's own UserExportDto -- a non-admin User with their bcrypt hash,
 * or, for a user imported from Keycloak who hasn't logged in yet, their Keycloak hash instead.
 * attributes is null only in exports made before users had names, an email and attributes: importing one of
 * those leaves these fields of an existing user as they are. groups (ids) is null in exports made before user groups, with the same effect.
 * id is what OIDC clients know the user by; null in exports made before users had one.
 */
public record UserExportDto(String username, String passwordHash, boolean disabled,
		@JsonInclude(JsonInclude.Include.NON_NULL) String legacyPasswordHash,
		@JsonInclude(JsonInclude.Include.NON_NULL) String firstName,
		@JsonInclude(JsonInclude.Include.NON_NULL) String lastName,
		@JsonInclude(JsonInclude.Include.NON_NULL) String email,
		@JsonInclude(JsonInclude.Include.NON_NULL) Map<String, Object> attributes,
		@JsonInclude(JsonInclude.Include.NON_NULL) List<String> groups,
		@JsonInclude(JsonInclude.Include.NON_NULL) String id) {

	public UserExportDto(String username, String passwordHash, boolean disabled, String legacyPasswordHash,
			String firstName, String lastName, String email, Map<String, Object> attributes, List<String> groups) {
		this(username, passwordHash, disabled, legacyPasswordHash, firstName, lastName, email, attributes, groups, null);
	}

	public UserExportDto(String username, String passwordHash, boolean disabled, String legacyPasswordHash,
			String firstName, String lastName, String email, Map<String, Object> attributes) {
		this(username, passwordHash, disabled, legacyPasswordHash, firstName, lastName, email, attributes, null);
	}

	public UserExportDto(String username, String passwordHash, boolean disabled, String legacyPasswordHash) {
		this(username, passwordHash, disabled, legacyPasswordHash, null, null, null, null);
	}

	public UserExportDto(String username, String passwordHash, boolean disabled) {
		this(username, passwordHash, disabled, null);
	}
}
