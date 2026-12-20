package online.selfieproxy.identityprovider.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.springframework.stereotype.Component;

/**
 * Checks a password against a hash imported from Keycloak (User.legacyPasswordHash), the same way
 * Keycloak's Argon2PasswordHashProvider does. Only the one format the import produces is accepted:
 * argon2id$v=1.3$m=KiB$t=iterations$p=parallelism$base64 salt$base64 32-byte hash.
 * Anything else is a failed login, never an error.
 */
@Component
public class LegacyPasswordVerifier {

	private static final int HASH_LENGTH = 32;
	private static final int MAX_MEMORY_KIB = 1024 * 1024;
	private static final int MAX_ITERATIONS = 100;
	private static final int MAX_PARALLELISM = 16;

	public record Argon2Hash(int memoryKib, int iterations, int parallelism, byte[] salt, byte[] hash) {
	}

	public static Optional<Argon2Hash> parse(String encoded) {
		if (encoded == null) {
			return Optional.empty();
		}
		String[] parts = encoded.split("\\$", -1);
		if (parts.length != 7 || !parts[0].equals("argon2id") || !parts[1].equals("v=1.3")) {
			return Optional.empty();
		}
		try {
			int memory = parameter(parts[2], "m=");
			int iterations = parameter(parts[3], "t=");
			int parallelism = parameter(parts[4], "p=");
			byte[] salt = Base64.getDecoder().decode(parts[5]);
			byte[] hash = Base64.getDecoder().decode(parts[6]);
			if (memory > MAX_MEMORY_KIB || memory < 8 * parallelism || iterations > MAX_ITERATIONS
					|| parallelism > MAX_PARALLELISM || salt.length == 0 || hash.length != HASH_LENGTH) {
				return Optional.empty();
			}
			return Optional.of(new Argon2Hash(memory, iterations, parallelism, salt, hash));
		} catch (IllegalArgumentException e) {
			return Optional.empty();
		}
	}

	private static int parameter(String part, String prefix) {
		if (!part.startsWith(prefix) || !part.substring(prefix.length()).matches("[0-9]{1,9}")) {
			throw new IllegalArgumentException("unexpected parameter");
		}
		int value = Integer.parseInt(part.substring(prefix.length()));
		if (value < 1) {
			throw new IllegalArgumentException("unexpected parameter");
		}
		return value;
	}

	public boolean matches(String password, String encoded) {
		if (password == null) {
			return false;
		}
		Optional<Argon2Hash> parsed = parse(encoded);
		if (parsed.isEmpty()) {
			return false;
		}
		Argon2Hash expected = parsed.get();
		return MessageDigest.isEqual(derive(password, expected), expected.hash());
	}

	static byte[] derive(String password, Argon2Hash parameters) {
		Argon2BytesGenerator generator = new Argon2BytesGenerator();
		generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
				.withVersion(Argon2Parameters.ARGON2_VERSION_13)
				.withMemoryAsKB(parameters.memoryKib())
				.withIterations(parameters.iterations())
				.withParallelism(parameters.parallelism())
				.withSalt(parameters.salt())
				.build());
		byte[] result = new byte[HASH_LENGTH];
		generator.generateBytes(password.getBytes(StandardCharsets.UTF_8), result);
		return result;
	}
}
