package online.selfieproxy.identityprovider.internalapi.dto;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One non-admin User as carried in a configuration export -- the bcrypt hash, never a plain
 * password, so an imported user keeps logging in with the password they already had. Only ever
 * exchanged with selfieproxy-portal's BackupService over the internal API. disabled is absent in exports
 * made before it existed, which binds to false. legacyPasswordHash: a user imported from Keycloak who
 * hasn't logged in since (see User), with passwordHash null -- left out when null.
 * attributes is null only in exports made before users had names, an email and attributes: importing one of
 * those leaves these fields of an existing user as they are. groups (ids) is null in exports made before user groups, with the same effect.
 * id (User.id) is null in exports made before users had one; the user then keeps or gets another.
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
