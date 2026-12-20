package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LegacyPasswordVerifierTest {

	private static final String PASSWORD = "Wachtwoord met ë en 🙂";
	private static final String HASH = LegacyHashes.argon2id(PASSWORD);

	private final LegacyPasswordVerifier verifier = new LegacyPasswordVerifier();

	@Test
	void acceptsTheRightPassword() {
		assertTrue(verifier.matches(PASSWORD, HASH));
	}

	@Test
	void rejectsAWrongPassword() {
		assertFalse(verifier.matches("Wachtwoord met e en 🙂", HASH));
		assertFalse(verifier.matches("", HASH));
		assertFalse(verifier.matches(null, HASH));
	}

	@Test
	void rejectsMalformedAndUnsupportedHashes() {
		String[] parts = HASH.split("\\$");
		String salt = parts[5];
		String hash = parts[6];
		String[] bad = {
				null,
				"",
				"garbage",
				HASH.replace("argon2id$", "argon2i$"),
				HASH.replace("v=1.3", "v=1.0"),
				HASH.replace("m=7168", "m=abc"),
				HASH.replace("t=5", "t=0"),
				HASH.replace("p=1", "p=-1"),
				HASH.replace("m=7168", "m=99999999"),
				"argon2id$v=1.3$m=7168$t=5$p=1$" + salt,
				"argon2id$v=1.3$m=7168$t=5$p=1$" + salt + "$not*base64",
				"argon2id$v=1.3$m=7168$t=5$p=1$" + salt + "$" + hash.substring(0, 20),
				HASH + "$extra",
				"$2a$10$abcdefghijklmnopqrstuuJ0z8yKqk8QJ1d5wJ3m6vBvB8l5o1mG",
		};
		for (String encoded : bad) {
			assertFalse(verifier.matches(PASSWORD, encoded), String.valueOf(encoded));
			assertTrue(LegacyPasswordVerifier.parse(encoded).isEmpty(), String.valueOf(encoded));
		}
	}
}
