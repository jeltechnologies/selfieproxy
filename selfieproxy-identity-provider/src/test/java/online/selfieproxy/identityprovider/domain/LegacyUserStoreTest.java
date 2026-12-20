package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyUserStoreTest {

	@TempDir
	Path dir;

	@Test
	void aMigrationShapedArrayReadsAsUsers() throws Exception {
		String legacy = LegacyHashes.argon2id("secret");
		Path file = dir.resolve("users.json");
		Files.writeString(file, "[ " + LegacyHashes.entry("arjen", legacy) + ", "
				+ LegacyHashes.entry("boukje", legacy).replace("\"disabled\" : false", "\"disabled\" : true") + " ]");

		UserStore store = new UserStore(file.toString());
		User arjen = store.find("arjen").orElseThrow();
		assertNull(arjen.passwordHash());
		assertFalse(arjen.disabled());
		assertNull(arjen.lastLoginAt());
		assertEquals(legacy, arjen.legacyPasswordHash());
		assertTrue(store.find("boukje").orElseThrow().disabled());
	}

	@Test
	void aFileWithoutTheLegacyFieldReadsAsNull() throws Exception {
		Path file = dir.resolve("users.json");
		Files.writeString(file, "[ { \"username\" : \"alice\", \"passwordHash\" : \"hash\" } ]");
		assertNull(new UserStore(file.toString()).find("alice").orElseThrow().legacyPasswordHash());
	}

	@Test
	void bcryptOnlyUsersAreWrittenAsBefore() throws Exception {
		Path file = dir.resolve("users.json");
		UserStore store = new UserStore(file.toString());
		store.add(new User("alice", "$2a$10$hash"));
		String written = Files.readString(file);
		assertFalse(written.contains("legacyPasswordHash"));

		store.setDisabled("alice", false);
		assertEquals(written, Files.readString(file));
	}

	@Test
	void migrationStoresBcryptAndDropsTheLegacyHash() throws Exception {
		Path file = dir.resolve("users.json");
		UserStore store = new UserStore(file.toString());
		store.add(new User("arjen", null, true, null, LegacyHashes.argon2id("secret")));
		store.rename("arjen", "arjen2");
		assertTrue(store.find("arjen2").orElseThrow().hasLegacyPassword());

		assertEquals("$2a$10$new", store.migrateLegacyToBcrypt("arjen2", "$2a$10$new").orElseThrow());
		assertEquals("$2a$10$new", store.migrateLegacyToBcrypt("arjen2", "$2a$10$other").orElseThrow());

		String written = Files.readString(file);
		assertTrue(written.contains("$2a$10$new"));
		assertFalse(written.contains("legacyPasswordHash"));
		assertFalse(written.contains("argon2id"));
		assertTrue(store.find("arjen2").orElseThrow().disabled());
		assertTrue(store.migrateLegacyToBcrypt("nobody", "$2a$10$x").isEmpty());
	}

	@Test
	void settingAPasswordDropsTheLegacyHash() {
		UserStore store = new UserStore(dir.resolve("users.json").toString());
		store.add(new User("arjen", null, false, null, LegacyHashes.argon2id("secret")));
		store.updatePassword("arjen", "$2a$10$new");
		assertFalse(store.find("arjen").orElseThrow().hasLegacyPassword());
	}
}
