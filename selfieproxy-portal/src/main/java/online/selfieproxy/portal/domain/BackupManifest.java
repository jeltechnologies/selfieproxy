package online.selfieproxy.portal.domain;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The full contents of a Selfie Proxy backup, serialized as manifest.json at
 * the root of the backup ZIP (see BackupService). Uses the same bespoke,
 * camelCase ObjectMapper convention as ServerStore/LocalWebsiteStore
 * (not the globally-configured snake_case one used for REST DTOs) since this
 * is an internal persistence format, not an API response.
 *
 * @param version        manifest schema version -- BackupService rejects any value it doesn't recognize
 * @param createdAt      ISO-8601 date-time (millisecond precision, with offset/zone) the backup was created, in the
 *                       browser's local timezone at download time -- see BackupController's {@code ?tz=} param, informational only
 * @param sourcePrimaryDomain the primary domain of the server the backup was taken from, informational only -- restore
 *                       never depends on it, since each item already carries its own domain (see Server.domain()/LocalWebsite.domain())
 * @param homelabs       every Homelab (Agent) name except the hidden "This Server" one -- see ThisServerAgentProperties
 * @param servers    every Server, the same merged view ServerController itself shows/edits
 * @param localWebsites  every Local Website's config; its content files live in the ZIP under local-websites/&lt;fqdn&gt;/
 * @param terminalSettings the SSH console's font size/font family/color theme (see TerminalSettingsStore) --
 *                       always included and always applied on restore, unconditionally: there's no
 *                       "pick some, not others" selection concept for a single global setting
 * @param loginPages     every login page the admin made, which WebConfig.loginPageId refers to by id. Like terminalSettings
 *                       always included and always restored. Their background images are in the ZIP under login-pages/.
 *                       Null in an export taken before this field existed.
 * @param users          non-admin Users (selfieproxy-identity-provider) with their bcrypt password hashes, so they
 *                       keep their passwords after an import. Never the admin account. Null in an export taken
 *                       before this field existed.
 * @param credentialsKeyId id of the homelab agent key (AgentKeyCrypto.keyId) every credential in this manifest is
 *                       encrypted to -- only set in the automatic copies agents download (see
 *                       BackupService.writeAgentBackup); null in a browser export, which carries no credentials.
 * @param userGroups     every user group except the built-in Administrators, which BackupUser.groups and WebConfig.groups
 *                       refer to by id. Null in an export taken before this field existed.
 * @param loginLanguages the texts of the languages the admin added, by language code, always included and always restored. Null in an
 *                       export taken before this field existed.
 * @param programs       every OIDC client, always included. An import only adds the ones that don't exist yet. Null in an export taken
 *                       before this field existed.
 *
 * An export taken before the UI followed the browser's light/dark preference also carries a "theme" field;
 * it is ignored, so those exports still import. So is "loginScreenSettings", the one login page there was
 * before there could be several.
 */
@JsonIgnoreProperties({"theme", "loginScreenSettings"})
public record BackupManifest(
		int version,
		String createdAt,
		String sourcePrimaryDomain,
		List<String> homelabs,
		List<Server> servers,
		List<LocalWebsite> localWebsites,
		TerminalSettings terminalSettings,
		List<LoginPage> loginPages,
		List<BackupUser> users,
		String credentialsKeyId,
		List<BackupUserGroup> userGroups,
		Map<String, LoginLanguageText> loginLanguages,
		List<BackupProgram> programs) {

	public BackupManifest(int version, String createdAt, String sourcePrimaryDomain, List<String> homelabs, List<Server> servers,
			List<LocalWebsite> localWebsites, TerminalSettings terminalSettings, List<LoginPage> loginPages,
			List<BackupUser> users, String credentialsKeyId, List<BackupUserGroup> userGroups, Map<String, LoginLanguageText> loginLanguages) {
		this(version, createdAt, sourcePrimaryDomain, homelabs, servers, localWebsites, terminalSettings, loginPages,
				users, credentialsKeyId, userGroups, loginLanguages, null);
	}

	public BackupManifest(int version, String createdAt, String sourcePrimaryDomain, List<String> homelabs, List<Server> servers,
			List<LocalWebsite> localWebsites, TerminalSettings terminalSettings, List<LoginPage> loginPages,
			List<BackupUser> users, String credentialsKeyId) {
		this(version, createdAt, sourcePrimaryDomain, homelabs, servers, localWebsites, terminalSettings, loginPages,
				users, credentialsKeyId, null, null);
	}

	public List<BackupProgram> programsOrEmpty() {
		return programs == null ? List.of() : programs;
	}

	public List<BackupUserGroup> userGroupsOrEmpty() {
		return userGroups == null ? List.of() : userGroups;
	}

	public Map<String, LoginLanguageText> loginLanguagesOrEmpty() {
		return loginLanguages == null ? Map.of() : loginLanguages;
	}

	public List<LoginPage> loginPagesOrEmpty() {
		return loginPages == null ? List.of() : loginPages;
	}

	public List<BackupUser> usersOrEmpty() {
		return users == null ? List.of() : users;
	}

	public boolean hasEncryptedCredentials() {
		return credentialsKeyId != null;
	}

	// Bumped 3->4 when the "exposedApps" field/concept was renamed to "servers" throughout the
	// Java codebase -- an old export is cleanly rejected by readManifest's version check instead
	// of silently deserializing with an empty/missing servers list.
	// Bumped 4->5 when Server.portForwarding changed from a single nullable PortForwardingConfig
	// to a List<PortForwardingConfig> (up to 8 forwarded ports per Server) -- an old export's
	// single-object shape wouldn't deserialize correctly against the new list-shaped field, so it
	// must be cleanly rejected here rather than silently misbehaving.
	public static final int CURRENT_VERSION = 5;
}
