package online.selfieproxy.identityprovider.domain;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
 * Keycloak hash as User.legacyPasswordHash, and the file is renamed to .done -- or to .error if it
 * is neither a JSON array of users nor a Keycloak realm export. Never stops the server from
 * starting. The file holds password hashes, so only usernames and skip reasons are ever logged.
 */
@Component
public class LegacyMigrationImporter {

	private static final Logger log = LoggerFactory.getLogger(LegacyMigrationImporter.class);

	private final Path path;
	private final UserStore userStore;
	private final AdminUserStore adminUserStore;
	private final AdminAuthProperties adminAuthProperties;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.build();

	public LegacyMigrationImporter(@Value("${users.store-path}") String storePath,
			@Value("${users.migrate-file-path:}") String migrateFilePath, UserStore userStore,
			AdminUserStore adminUserStore, AdminAuthProperties adminAuthProperties) {
		this.path = migrateFilePath == null || migrateFilePath.isBlank()
				? Path.of(storePath).toAbsolutePath().resolveSibling("users-migrate.json")
				: Path.of(migrateFilePath);
		this.userStore = userStore;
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
		Map<String, String> skipped = new LinkedHashMap<>();
		String adminUsername = adminUsername();
		for (Entry candidate : entries) {
			User entry = candidate.user();
			String username = entry == null || entry.username() == null ? "" : entry.username();
			String reason = candidate.reason() != null ? candidate.reason()
					: skipReason(entry, username, adminUsername);
			if (reason == null) {
				try {
					userStore.add(new User(username, null, entry.disabled(), null, entry.legacyPasswordHash()));
					imported.add(username);
				} catch (RuntimeException e) {
					reason = "could not be saved";
				}
			}
			if (reason != null) {
				skipped.put(username.isBlank() ? "(no username)" : username, reason);
			}
		}
		log.info("User migration from {}: {} imported {}, {} skipped {}", path, imported.size(), imported,
				skipped.size(), skipped);
		rename(".done");
	}

	private record Entry(User user, String reason) {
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
		if (userStore.find(username).isPresent()) {
			return "user already exists";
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
