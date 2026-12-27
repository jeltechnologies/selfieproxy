package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import online.selfieproxy.identityprovider.config.AdminAuthProperties;

@ExtendWith(OutputCaptureExtension.class)
class LegacyMigrationImporterTest {

	@TempDir
	Path dir;

	private Path storeFile;
	private Path migrateFile;
	private UserStore userStore;
	private UserGroupStore userGroupStore;
	private LegacyMigrationImporter importer;

	@BeforeEach
	void setUp() {
		storeFile = dir.resolve("users.json");
		migrateFile = dir.resolve("users-migrate.json");
		userStore = new UserStore(storeFile.toString());
		userGroupStore = new UserGroupStore(dir.resolve("user-groups.json").toString());
		AdminAuthProperties auth = new AdminAuthProperties("admin", "bootstrap-password");
		AdminUserStore adminUserStore = new AdminUserStore(dir.resolve("admin-user.json").toString(), auth,
				new BCryptPasswordEncoder());
		adminUserStore.bootstrapIfAbsent();
		importer = new LegacyMigrationImporter(storeFile.toString(), "", userStore, userGroupStore, adminUserStore, auth);
	}

	@Test
	void noFileChangesNothing() {
		importer.importIfPresent();
		assertFalse(Files.exists(storeFile));
		assertFalse(Files.exists(dir.resolve("users-migrate.json.done")));
	}

	@Test
	void aValidFileIsImportedAndRenamed(CapturedOutput output) throws Exception {
		String legacy = LegacyHashes.argon2id("secret");
		Files.writeString(migrateFile, "[ " + LegacyHashes.entry("arjen", legacy) + ", "
				+ LegacyHashes.entry("boukje", legacy).replace("\"disabled\" : false", "\"disabled\" : true") + " ]");

		importer.importIfPresent();

		assertFalse(Files.exists(migrateFile));
		assertTrue(Files.exists(dir.resolve("users-migrate.json.done")));
		assertEquals(List.of("arjen", "boukje"), userStore.list().stream().map(User::username).toList());
		assertEquals(legacy, userStore.find("arjen").orElseThrow().legacyPasswordHash());
		assertTrue(userStore.find("boukje").orElseThrow().disabled());
		assertTrue(output.getOut().contains("2 imported [arjen, boukje], 0 skipped"), output.getOut());
		assertFalse(output.getOut().contains(legacy.split("\\$")[5]), "salt logged");
	}

	@Test
	void badEntriesAreSkippedAndTheRestImported(CapturedOutput output) throws Exception {
		String legacy = LegacyHashes.argon2id("secret");
		userStore.add(new User("existing", "$2a$10$keep"));
		Files.writeString(migrateFile, "[ "
				+ LegacyHashes.entry("good", legacy) + ", "
				+ LegacyHashes.entry("broken", "argon2id$v=1.3$m=7168$t=5$p=1$abc") + ", "
				+ LegacyHashes.entry("withbcrypt", legacy).replace("\"passwordHash\" : null", "\"passwordHash\" : \"$2a$10$x\"") + ", "
				+ LegacyHashes.entry("existing", legacy) + ", "
				+ LegacyHashes.entry("admin", legacy) + ", "
				+ LegacyHashes.entry("  ", legacy) + " ]");

		importer.importIfPresent();

		assertEquals(List.of("existing", "good"), userStore.list().stream().map(User::username).sorted().toList());
		assertEquals("$2a$10$keep", userStore.find("existing").orElseThrow().passwordHash());
		assertFalse(userStore.find("existing").orElseThrow().hasLegacyPassword());
		assertTrue(Files.exists(dir.resolve("users-migrate.json.done")));
		String log = output.getOut();
		assertTrue(log.contains("1 imported [good], 5 skipped"), log);
		assertTrue(log.contains("broken=legacyPasswordHash missing or not in a supported format"), log);
		assertTrue(log.contains("withbcrypt=has a passwordHash"), log);
		assertTrue(log.contains("existing=user already exists"), log);
		assertTrue(log.contains("admin=username is used by the admin"), log);
		assertTrue(log.contains("(no username)=no username"), log);
		assertFalse(log.contains(legacy.split("\\$")[5]), "salt logged");
	}

	@Test
	void anUnreadableFileIsRenamedToErrorAndNothingChanges() throws Exception {
		userStore.add(new User("existing", "$2a$10$keep"));
		String before = Files.readString(storeFile);
		Files.writeString(migrateFile, "{ not json");

		importer.importIfPresent();

		assertTrue(Files.exists(dir.resolve("users-migrate.json.error")));
		assertFalse(Files.exists(migrateFile));
		assertEquals(before, Files.readString(storeFile));
	}

	@Test
	void theFileCanBeNamedExplicitly() throws Exception {
		Path elsewhere = dir.resolve("import.json");
		Files.writeString(elsewhere, "[ " + LegacyHashes.entry("arjen", LegacyHashes.argon2id("secret")) + " ]");
		AdminAuthProperties auth = new AdminAuthProperties("admin", "x");
		new LegacyMigrationImporter(storeFile.toString(), elsewhere.toString(), userStore, userGroupStore,
				new AdminUserStore(dir.resolve("admin-user.json").toString(), auth, new BCryptPasswordEncoder()),
				auth).importIfPresent();
		assertTrue(userStore.find("arjen").isPresent());
		assertTrue(Files.exists(dir.resolve("import.json.done")));
	}

	@Test
	void aKeycloakRealmExportIsReadDirectly(CapturedOutput output) throws Exception {
		String legacy = LegacyHashes.argon2id("secret");
		String[] parts = legacy.split("\\$");
		Files.writeString(migrateFile, "{ \"realm\" : \"main\", \"users\" : [ "
				+ keycloakUser("arjen", true, argon2Credential(parts)) + ", "
				+ keycloakUser("boukje", false, argon2Credential(parts)) + ", "
				+ keycloakUser("service-account-photos", true, "") + ", "
				+ keycloakUser("oldhash", true, "{ \"type\" : \"password\", \"secretData\" : \"{\\\"value\\\":\\\"x\\\",\\\"salt\\\":\\\"y\\\"}\", "
						+ "\"credentialData\" : \"{\\\"hashIterations\\\":27500,\\\"algorithm\\\":\\\"pbkdf2-sha256\\\"}\" }")
				+ " ] }");

		importer.importIfPresent();

		assertTrue(Files.exists(dir.resolve("users-migrate.json.done")));
		assertEquals(List.of("arjen", "boukje"), userStore.list().stream().map(User::username).toList());
		assertEquals(legacy, userStore.find("arjen").orElseThrow().legacyPasswordHash());
		assertTrue(new LegacyPasswordVerifier().matches("secret", userStore.find("arjen").orElseThrow().legacyPasswordHash()));
		assertFalse(userStore.find("arjen").orElseThrow().disabled());
		assertTrue(userStore.find("boukje").orElseThrow().disabled());
		String log = output.getOut();
		assertTrue(log.contains("2 imported [arjen, boukje], 2 skipped"), log);
		assertTrue(log.contains("service-account-photos=no password in the Keycloak export"), log);
		assertTrue(log.contains("oldhash=Keycloak password is not an Argon2id 1.3 hash"), log);
		assertFalse(log.contains(parts[5]), "salt logged");
	}

	@Test
	void existingUsersOnlyGetWhatTheyDoNotHaveYet(CapturedOutput output) throws Exception {
		String[] parts = LegacyHashes.argon2id("secret").split("\\$");
		userStore.add(new User("arjen", "$2a$10$keep", true, null, null).withProfile("Own", null, null, Map.of("locale", "en")));
		userStore.add(new User("boukje", "$2a$10$keep"));
		userStore.add(new User("carla", "$2a$10$keep").withProfile(null, null, "dirk@example.com", null));
		Files.writeString(migrateFile, "{ \"users\" : [ "
				+ withProfile(keycloakUser("arjen", true, argon2Credential(parts)), "[\"12\"]", "[\"12\"]") + ", "
				+ withProfile(keycloakUser("boukje", true, argon2Credential(parts)), "[\"12\"]", "[\"13\"]") + ", "
				+ withProfile(keycloakUser("dirk", true, argon2Credential(parts)), "null", "[\"14\"]") + " ] }");

		importer.importIfPresent();

		User arjen = userStore.find("arjen").orElseThrow();
		assertEquals("$2a$10$keep", arjen.passwordHash());
		assertFalse(arjen.hasLegacyPassword());
		assertTrue(arjen.disabled());
		assertEquals("Own", arjen.firstName());
		assertEquals("Last", arjen.lastName());
		assertEquals("arjen@example.com", arjen.email());
		assertEquals(Map.of("locale", "en", "familie_archief_person_nr", 12), arjen.attributes());
		assertEquals(Map.of("locale", "nl"), userStore.find("boukje").orElseThrow().attributes(), "two different numbers");
		User dirk = userStore.find("dirk").orElseThrow();
		assertEquals(null, dirk.email(), "already in use by carla");
		assertEquals(14, dirk.attributes().get("familie_archief_person_nr"));
		String log = output.getOut();
		assertTrue(log.contains("1 imported [dirk], 0 skipped {}, 2 existing completed [arjen, boukje]"), log);
		assertFalse(log.contains("@example.com"), "email logged");
	}

	@Test
	void keycloakIdsAndRolesAreTakenOver() throws Exception {
		String[] parts = LegacyHashes.argon2id("secret").split("\\$");
		userStore.add(new User("arjen", "$2a$10$keep"));
		String photosUsers = userGroupStore.findOrAdd("group-1", "photos-user").id();
		String export = "{ \"users\" : [ " + withRoles(keycloakUser("arjen", true, argon2Credential(parts)), "id-arjen", "photos-user") + ", "
				+ withRoles(keycloakUser("boukje", true, argon2Credential(parts)), "id-boukje", "photos-admin") + ", "
				+ withRoles(keycloakUser("service-account-photos", true, ""), "id-service", "other") + " ] }";
		Files.writeString(migrateFile, export);
		importer.importIfPresent();

		User arjen = userStore.find("arjen").orElseThrow();
		assertEquals("id-arjen", arjen.id());
		assertEquals("$2a$10$keep", arjen.passwordHash());
		assertEquals(java.util.Set.of(photosUsers), arjen.groups());
		assertEquals("id-boukje", userStore.find("boukje").orElseThrow().id());
		assertEquals(List.of("photos-admin", "photos-user"), userGroupStore.list().stream().map(UserGroup::name).sorted().toList());

		List<User> before = userStore.list();
		Files.writeString(migrateFile, export);
		importer.importIfPresent();
		assertEquals(before, userStore.list(), "a second time changes nothing");
	}

	private static String withRoles(String user, String id, String role) {
		return user.replace("\"id\" : \"x\"", "\"id\" : \"" + id + "\", \"realmRoles\" : [ \"default-roles-main\", \"" + role + "\" ]");
	}

	private static String withProfile(String user, String personNr, String otherSpelling) {
		return user.replaceFirst("\\{", "{ \"firstName\" : \"First\", \"lastName\" : \"Last\", \"attributes\" : { \"locale\" : [\"nl\"], "
				+ "\"familiearchief_person_nr\" : " + personNr + ", \"familiearchief-personnr\" : " + otherSpelling + " },");
	}

	private static String keycloakUser(String username, boolean enabled, String credential) {
		return "{ \"id\" : \"x\", \"username\" : \"" + username + "\", \"email\" : \"" + username
				+ "@example.com\", \"enabled\" : " + enabled + ", \"credentials\" : [ " + credential + " ] }";
	}

	private static String argon2Credential(String[] parts) {
		return "{ \"type\" : \"password\", \"secretData\" : \"{\\\"value\\\":\\\"" + parts[6]
				+ "\\\",\\\"salt\\\":\\\"" + parts[5] + "\\\",\\\"additionalParameters\\\":{}}\", "
				+ "\"credentialData\" : \"{\\\"hashIterations\\\":5,\\\"algorithm\\\":\\\"argon2\\\","
				+ "\\\"additionalParameters\\\":{\\\"hashLength\\\":[\\\"32\\\"],\\\"memory\\\":[\\\"7168\\\"],"
				+ "\\\"type\\\":[\\\"id\\\"],\\\"version\\\":[\\\"1.3\\\"],\\\"parallelism\\\":[\\\"1\\\"]}}\" }";
	}
}
