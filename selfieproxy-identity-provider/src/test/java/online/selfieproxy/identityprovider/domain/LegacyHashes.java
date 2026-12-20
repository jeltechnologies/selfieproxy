package online.selfieproxy.identityprovider.domain;

import java.security.SecureRandom;
import java.util.Base64;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/** Synthetic Keycloak-style Argon2id hashes, made with Bouncy Castle independently of LegacyPasswordVerifier. */
public final class LegacyHashes {

	private LegacyHashes() {
	}

	public static String argon2id(String password) {
		byte[] salt = new byte[16];
		new SecureRandom().nextBytes(salt);
		Argon2BytesGenerator generator = new Argon2BytesGenerator();
		generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
				.withVersion(Argon2Parameters.ARGON2_VERSION_13)
				.withMemoryAsKB(7168)
				.withIterations(5)
				.withParallelism(1)
				.withSalt(salt)
				.build());
		byte[] hash = new byte[32];
		generator.generateBytes(password.toCharArray(), hash);
		return "argon2id$v=1.3$m=7168$t=5$p=1$" + Base64.getEncoder().encodeToString(salt) + "$"
				+ Base64.getEncoder().encodeToString(hash);
	}

	public static String entry(String username, String legacyHash) {
		return "{ \"username\" : \"" + username + "\", \"passwordHash\" : null, \"disabled\" : false, "
				+ "\"lastLoginAt\" : null, \"legacyPasswordHash\" : \"" + legacyHash + "\" }";
	}
}
