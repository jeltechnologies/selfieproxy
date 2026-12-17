package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UserStoreTest {

	@TempDir
	Path dir;

	@Test
	void aFileFromBeforeDisabledExistedStillReads() throws Exception {
		Path file = dir.resolve("users.json");
		Files.writeString(file, "[ { \"username\" : \"alice\", \"passwordHash\" : \"hash\" } ]");
		UserStore store = new UserStore(file.toString());

		User alice = store.find("alice").orElseThrow();
		assertFalse(alice.disabled());
		assertNull(alice.lastLoginAt());
	}

	@Test
	void disabledAndLastLoginSurviveRenameAndPasswordChange() {
		UserStore store = new UserStore(dir.resolve("users.json").toString());
		store.add(new User("alice", "hash"));
		Instant at = Instant.parse("2026-12-17T10:00:00Z");
		store.recordLogin("alice", at);
		store.setDisabled("alice", true);
		store.rename("alice", "alice2");
		store.updatePassword("alice2", "other");

		User user = new UserStore(dir.resolve("users.json").toString()).find("alice2").orElseThrow();
		assertTrue(user.disabled());
		assertEquals(at, user.lastLoginAt());
		assertEquals("other", user.passwordHash());
	}
}
