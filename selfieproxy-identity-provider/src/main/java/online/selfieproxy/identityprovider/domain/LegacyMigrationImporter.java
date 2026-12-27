package online.selfieproxy.identityprovider.domain;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import online.selfieproxy.identityprovider.config.AdminAuthProperties;

/**
 * Imports users exported from Keycloak once, at startup: if users-migrate.json exists next to the
 * user store (or at users.migrate-file-path), every entry not already present is added with its
 * Keycloak hash as User.legacyPasswordHash and its names, email and attributes. A user that is already
 * present only gets those of the latter it doesn't have yet. Keycloak's user id and realm roles are taken over for both: the id
 * because OIDC clients may have stored it, the roles as user groups with the same name. The file is then renamed to .done -- or to .error if it
 * is neither a JSON array of users nor a Keycloak realm export. Never stops the server from
 * starting. The file holds password hashes, so only usernames and skip reasons are ever logged.
 */
@Component
public class LegacyMigrationImporter {

	private static final Logger log = LoggerFactory.getLogger(LegacyMigrationImporter.class);

	private final Path path;
	private final UserStore userStore;
	private final UserGroupStore userGroupStore;
	private final AdminUserStore adminUserStore;
	private final AdminAuthProperties adminAuthProperties;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.build();

	public LegacyMigrationImporter(@Value("${users.store-path}") String storePath,
			@Value("${users.migrate-file-path:}") String migrateFilePath, UserStore userStore,
			UserGroupStore userGroupStore, AdminUserStore adminUserStore, AdminAuthProperties adminAuthProperties) {
		this.path = migrateFilePath == null || migrateFilePath.isBlank()
				? Path.of(storePath).toAbsolutePath().resolveSibling("users-migrate.json")
				: Path.of(migrateFilePath);
		this.userStore = userStore;
		this.userGroupStore = userGroupStore;
		this.adminUserStore = adminUserStore;
		this.adminAuthProperties = adminAuthProperties;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void importIfPresent() {
		if (!Files.exists(path)) {
			log.debug("No user migration file at {}", path);
			return;
		}
		List<Entry> entries;
		try {
			entries = read();
		} catch (Exception e) {
			log.error("User migration file {} is neither a JSON array of users nor a Keycloak realm export, nothing imported",
					path);
			rename(".error");
			return;
		}

		List<String> imported = new ArrayList<>();
		List<String> updated = new ArrayList<>();
		Map<String, String> skipped = new LinkedHashMap<>();
		String adminUsername = adminUsername();
		for (Entry candidate : entries) {
			User entry = candidate.user();
			String username = entry == null || entry.username() == null ? "" : entry.username();
			if (!username.isBlank() && userStore.find(username).isPresent()) {
				boolean completed = fillProfile(entry, adminUsername);
				if (takeOverIdAndRoles(entry, candidate.roles()) || completed) {
					updated.add(username);
				} else {
					skipped.put(username, "user already exists");
				}
				continue;
			}
			String reason = candidate.reason() != null ? candidate.reason()
					: skipReason(entry, username, adminUsername);
			if (reason == null) {
				try {
					userStore.add(new User(username, null, entry.disabled(), null, entry.legacyPasswordHash())
							.withProfile(UserProfiles.blankToNull(entry.firstName()), UserProfiles.blankToNull(entry.lastName()),
									usableEmail(entry, adminUsername), UserProfiles.attributes(entry.attributes())));
					takeOverIdAndRoles(entry, candidate.roles());
					imported.add(username);
				} catch (RuntimeException e) {
					reason = "could not be saved";
				}
			}
			if (reason != null) {
				skipped.put(username.isBlank() ? "(no username)" : username, reason);
			}
		}
		log.info("User migration from {}: {} imported {}, {} skipped {}, {} existing completed {}", path, imported.size(), imported,
				skipped.size(), skipped, updated.size(), updated);
		rename(".done");
	}

	/** Returns whether anything changed. The id in the file wins, whatever the user had. */
	private boolean takeOverIdAndRoles(User entry, List<String> roles) {
		User before = userStore.find(entry.username()).orElseThrow();
		Set<String> groups = new LinkedHashSet<>(before.groups());
		for (String role : roles) {
			try {
				groups.add(userGroupStore.findOrAdd(UUID.randomUUID().toString(), role).id());
			} catch (UserGroupStore.InvalidNameException e) {
				log.warn("User migration: role {} of {} can't be a user group: {}", role, entry.username(), e.getMessage());
			}
		}
		String id = UserProfiles.blankToNull(entry.id());
		boolean idFree = id != null && userStore.findById(id).isEmpty();
		userStore.update(entry.username(), user -> (idFree ? user.withId(id) : user).withGroups(groups));
		return !userStore.find(entry.username()).orElseThrow().equals(before);
	}

	/** Gives an existing user the names, email and attributes they don't have yet, and nothing else. False if there were none. */
	private boolean fillProfile(User entry, String adminUsername) {
		User before = userStore.find(entry.username()).orElseThrow();
		String email = before.email() != null ? null : usableEmail(entry, adminUsername);
		try {
			userStore.update(entry.username(), user -> {
				Map<String, Object> attributes = new LinkedHashMap<>(user.attributes());
				UserProfiles.attributes(entry.attributes()).forEach(attributes::putIfAbsent);
				return user.withProfile(
						user.firstName() != null ? user.firstName() : UserProfiles.blankToNull(entry.firstName()),
						user.lastName() != null ? user.lastName() : UserProfiles.blankToNull(entry.lastName()),
						user.email() != null ? user.email() : email, attributes);
			});
		} catch (RuntimeException e) {
			log.warn("User migration: the profile of {} could not be saved", entry.username());
			return false;
		}
		return !userStore.find(entry.username()).orElseThrow().equals(before);
	}

	/** The entry's email, or null if there is none or it can't be used; the user is still imported then. */
	private String usableEmail(User entry, String adminUsername) {
		String email = UserProfiles.blankToNull(entry.email());
		if (email == null) {
			return null;
		}
		boolean taken = email.equalsIgnoreCase(adminUsername) || userStore.list().stream()
				.filter(other -> !other.username().equals(entry.username()))
				.anyMatch(other -> email.equalsIgnoreCase(other.email()) || email.equalsIgnoreCase(other.username()));
		if (taken || !UserProfiles.isEmail(email)) {
			log.warn("User migration: the email address of {} is left out, it is {}", entry.username(),
					taken ? "already in use" : "not valid");
			return null;
		}
		return email;
	}

	private record Entry(User user, String reason, List<String> roles) {

		Entry(User user, String reason) {
			this(user, reason, List.of());
		}
	}

	private List<Entry> read() {
		JsonNode root = objectMapper.readTree(path.toFile());
		if (root.isArray()) {
			JavaType listType = objectMapper.getTypeFactory().constructCollectionType(ArrayList.class, User.class);
			List<User> users = objectMapper.treeToValue(root, listType);
			return users.stream().map(user -> new Entry(user, null)).toList();
		}
		JsonNode users = root.path("users");
		if (!root.isObject() || !users.isArray()) {
			throw new IllegalArgumentException("not a user list");
		}
		List<Entry> entries = new ArrayList<>();
		for (JsonNode user : users) {
			entries.add(fromKeycloak(user));
		}
		return entries;
	}

	/**
	 * One user of a Keycloak realm export (kc.sh export, or the admin console's partial export): its
	 * password credential's credentialData/secretData are JSON strings holding the Argon2 parameters,
	 * salt and hash, which become one legacyPasswordHash string.
	 */
	private Entry fromKeycloak(JsonNode node) {
		Entry entry = credentialsFromKeycloak(node);
		return new Entry(entry.user().withProfile(node.path("firstName").asString(null), node.path("lastName").asString(null),
				node.path("email").asString(null), attributesFromKeycloak(node)).withId(node.path("id").asString(null)), entry.reason(), roles(node));
	}

	/** Without the roles that Keycloak itself gives to everyone. */
	private static List<String> roles(JsonNode node) {
		List<String> roles = new ArrayList<>();
		for (JsonNode role : node.path("realmRoles")) {
			String name = role.asString("");
			if (!name.isBlank() && !name.startsWith("default-roles-") && !name.equals("offline_access") && !name.equals("uma_authorization")) {
				roles.add(name);
			}
		}
		return roles;
	}

	/** Keycloak keeps every attribute as a list of texts. The person number had two spellings there. */
	private Map<String, Object> attributesFromKeycloak(JsonNode node) {
		JsonNode attributes = node.path("attributes");
		Map<String, Object> result = new LinkedHashMap<>();
		String personNr = UserProfiles.blankToNull(attributes.path("familiearchief_person_nr").path(0).asString(null));
		String otherSpelling = UserProfiles.blankToNull(attributes.path("familiearchief-personnr").path(0).asString(null));
		if (personNr != null && otherSpelling != null && !personNr.equals(otherSpelling)) {
			log.warn("User migration: {} has two different family archive person numbers, neither is imported",
					node.path("username").asString(""));
		} else if (personNr != null || otherSpelling != null) {
			result.put("familie_archief_person_nr", personNr != null ? personNr : otherSpelling);
		}
		String locale = UserProfiles.blankToNull(attributes.path("locale").path(0).asString(null));
		if (locale != null) {
			result.put("locale", locale);
		}
		return result;
	}

	private Entry credentialsFromKeycloak(JsonNode node) {
		String username = node.path("username").asString("");
		boolean disabled = !node.path("enabled").asBoolean(true);
		JsonNode password = null;
		for (JsonNode credential : node.path("credentials")) {
			if ("password".equals(credential.path("type").asString(""))) {
				password = credential;
				break;
			}
		}
		if (password == null) {
			return new Entry(new User(username, null, disabled, null, null), "no password in the Keycloak export");
		}
		try {
			JsonNode data = objectMapper.readTree(password.path("credentialData").asString(""));
			JsonNode secret = objectMapper.readTree(password.path("secretData").asString(""));
			JsonNode parameters = data.path("additionalParameters");
			if (!"argon2".equals(data.path("algorithm").asString(""))
					|| !"id".equals(parameters.path("type").path(0).asString(""))
					|| !"1.3".equals(parameters.path("version").path(0).asString(""))) {
				return new Entry(new User(username, null, disabled, null, null),
						"Keycloak password is not an Argon2id 1.3 hash");
			}
			String hash = "argon2id$v=1.3$m=" + parameters.path("memory").path(0).asString("")
					+ "$t=" + data.path("hashIterations").asString("")
					+ "$p=" + parameters.path("parallelism").path(0).asString("")
					+ "$" + secret.path("salt").asString("") + "$" + secret.path("value").asString("");
			return new Entry(new User(username, null, disabled, null, hash), null);
		} catch (RuntimeException e) {
			return new Entry(new User(username, null, disabled, null, null),
					"Keycloak password credential could not be read");
		}
	}

	private String skipReason(User entry, String username, String adminUsername) {
		if (username.isBlank()) {
			return "no username";
		}
		if (username.chars().anyMatch(Character::isWhitespace)) {
			return "username contains spaces";
		}
		if (username.equals(adminUsername)) {
			return "username is used by the admin";
		}
		if (entry.passwordHash() != null) {
			return "has a passwordHash, only a legacyPasswordHash is expected";
		}
		if (LegacyPasswordVerifier.parse(entry.legacyPasswordHash()).isEmpty()) {
			return "legacyPasswordHash missing or not in a supported format";
		}
		return null;
	}

	private String adminUsername() {
		try {
			return adminUserStore.load().username();
		} catch (RuntimeException e) {
			return adminAuthProperties.username();
		}
	}

	private void rename(String suffix) {
		Path target = path.resolveSibling(path.getFileName() + suffix);
		try {
			Files.move(path, target, StandardCopyOption.REPLACE_EXISTING);
		} catch (Exception e) {
			log.error("Could not rename {} to {}, it will be read again at the next start", path, target);
		}
	}
}
