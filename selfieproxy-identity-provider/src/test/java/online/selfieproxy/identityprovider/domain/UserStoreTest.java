package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import online.selfieproxy.identityprovider.domain.UserStore.TakenException;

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
	void everyChangeKeepsTheProfile() {
		UserStore store = new UserStore(dir.resolve("users.json").toString());
		store.add(new User("alice", null, false, null, "legacy").withProfile("Alice", "Jansen", "alice@example.com",
				Map.of("familie_archief_person_nr", 123)).withGroups(List.of("g1", "g2")));
		store.recordLogin("alice", Instant.now());
		store.setDisabled("alice", true);
		store.migrateLegacyToBcrypt("alice", "hash");
		store.updatePassword("alice", "other");
		store.rename("alice", "alice2");

		User user = new UserStore(dir.resolve("users.json").toString()).find("alice2").orElseThrow();
		assertEquals("Alice", user.firstName());
		assertEquals("Jansen", user.lastName());
		assertEquals("alice@example.com", user.email());
		assertEquals(Map.of("familie_archief_person_nr", 123), user.attributes());
		assertEquals(List.of("g1", "g2"), List.copyOf(user.groups()));
	}

	@Test
	void aUserIsFoundByUsernameOrEmail() {
		UserStore store = new UserStore(dir.resolve("users.json").toString());
		store.add(new User("alice", "hash").withProfile(null, null, "Alice@Example.com", null));
		assertEquals("alice", store.findByLogin("alice").orElseThrow().username());
		assertEquals("alice", store.findByLogin("alice@example.COM").orElseThrow().username());
		assertTrue(store.findByLogin("ALICE").isEmpty());
	}

	@Test
	void noTwoUsersShareAUsernameOrEmail() {
		UserStore store = new UserStore(dir.resolve("users.json").toString());
		store.add(new User("alice", "hash").withProfile(null, null, "alice@example.com", null));
		store.add(new User("bob@example.com", "hash").withProfile(null, null, "bob@example.com", null));

		assertThrows(TakenException.class, () -> store.add(new User("alice", "hash")));
		assertThrows(TakenException.class, () -> store.add(new User("Alice@example.com", "hash")));
		assertThrows(TakenException.class, () -> store.update("alice", u -> u.withProfile(null, null, "BOB@example.com", null)));
		assertThrows(TakenException.class, () -> store.rename("alice", "bob@example.com"));
		assertEquals("alice@example.com", store.find("alice").orElseThrow().email());
	}

	@Test
	void onlyPlainWholeNumbersBecomeNumbers() {
		Map<String, Object> input = new LinkedHashMap<>();
		for (String value : List.of("123", "0", "-5", "9007199254740991", "9007199254740992", "007", "1.5", "+31", "a,b", "")) {
			input.put("n" + value, value);
		}
		input.put(" ", "dropped");
		Map<String, Object> stored = UserProfiles.attributes(input);
		assertEquals(123, stored.get("n123"));
		assertEquals(0, stored.get("n0"));
		assertEquals(-5, stored.get("n-5"));
		assertEquals(9007199254740991L, stored.get("n9007199254740991"));
		for (String text : List.of("9007199254740992", "007", "1.5", "+31", "a,b", "")) {
			assertEquals(text, stored.get("n" + text));
		}
		assertEquals(10, stored.size());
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
