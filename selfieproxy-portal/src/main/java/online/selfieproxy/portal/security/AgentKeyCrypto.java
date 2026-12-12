package online.selfieproxy.portal.security;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.spec.SecretKeySpec;

import com.exceptionfactory.jagged.RecipientStanzaReader;
import com.exceptionfactory.jagged.RecipientStanzaWriter;
import com.exceptionfactory.jagged.framework.stream.StandardDecryptingChannelFactory;
import com.exceptionfactory.jagged.framework.stream.StandardEncryptingChannelFactory;
import com.exceptionfactory.jagged.x25519.X25519KeyFactory;
import com.exceptionfactory.jagged.x25519.X25519RecipientStanzaReaderFactory;
import com.exceptionfactory.jagged.x25519.X25519RecipientStanzaWriterFactory;

/**
 * age (https://age-encryption.org) X25519 encryption of the individual credential values in a
 * configuration export a homelab agent downloads for disaster recovery -- see
 * selfieproxy-portal/CLAUDE.md's "Automatic copies in homelabs". The agent generates the key pair
 * and keeps the private key (AGE-SECRET-KEY-1...) in its own backups folder; this server only
 * ever sees the public key (age1...), passed with each download, so it can encrypt but never
 * decrypt. Decryption happens once, during an import, with the private key the admin uploads or
 * pastes -- it's never stored.
 *
 * An encrypted value is "age:" + standard Base64 of the binary age file, so it can't be mistaken
 * for a plain value or for this server's own NetworkServiceCredentialCipher ciphertext.
 */
public final class AgentKeyCrypto {

	public static final String ENCRYPTED_PREFIX = "age:";

	private static final Pattern RECIPIENT = Pattern.compile("^age1[02-9ac-hj-np-z]{58}$");
	private static final Pattern IDENTITY_LINE = Pattern.compile("AGE-SECRET-KEY-1[0-9A-Z]{58}");

	private AgentKeyCrypto() {
	}

	public static boolean isValidRecipient(String recipient) {
		if (recipient == null || !RECIPIENT.matcher(recipient).matches()) {
			return false;
		}
		try {
			X25519RecipientStanzaWriterFactory.newRecipientStanzaWriter(recipient);
			return true;
		} catch (GeneralSecurityException | RuntimeException e) {
			return false;
		}
	}

	/**
	 * Short id of an agent key, derived from its public key: "k" + the first 6 hex characters of
	 * SHA-256 over the age1... string. selfieproxy-reverseproxy's agent computes the exact same
	 * value (agent_backup.go's keyId) and puts it at the end of every ZIP's filename, so an import
	 * can say which key a ZIP needs.
	 */
	public static String keyId(String recipient) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(recipient.getBytes(StandardCharsets.US_ASCII));
			return "k" + HexFormat.of().formatHex(digest, 0, 3);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	public static boolean isEncrypted(String value) {
		return value != null && value.startsWith(ENCRYPTED_PREFIX);
	}

	/** Returns null for a null/empty plaintext -- nothing to protect. */
	public static String encrypt(String plaintext, String recipient) {
		if (plaintext == null || plaintext.isEmpty()) {
			return null;
		}
		try {
			RecipientStanzaWriter writer = X25519RecipientStanzaWriterFactory.newRecipientStanzaWriter(recipient);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			try (WritableByteChannel channel = new StandardEncryptingChannelFactory()
					.newEncryptingChannel(Channels.newChannel(out), List.of(writer))) {
				channel.write(ByteBuffer.wrap(plaintext.getBytes(StandardCharsets.UTF_8)));
			}
			return ENCRYPTED_PREFIX + Base64.getEncoder().encodeToString(out.toByteArray());
		} catch (GeneralSecurityException | IOException e) {
			throw new IllegalStateException("Failed to encrypt credential for the homelab agent key", e);
		}
	}

	/** The agent's public key (age1...) for its private key -- the same pair the agent's key file holds. */
	public static String recipientOf(String identity) throws GeneralSecurityException {
		return new X25519KeyFactory().translateKey(new SecretKeySpec(identity.getBytes(StandardCharsets.US_ASCII), "X25519")).toString();
	}

	/**
	 * The private key (AGE-SECRET-KEY-1...) from a pasted text or the agent's key file -- the
	 * key file has comment lines above it, and a paste may carry stray whitespace. Returns null if
	 * there's no key in it at all.
	 */
	public static String extractIdentity(String keyText) {
		if (keyText == null) {
			return null;
		}
		Matcher matcher = IDENTITY_LINE.matcher(keyText.toUpperCase());
		return matcher.find() ? matcher.group() : null;
	}

	/** @throws GeneralSecurityException if identity is not the key value was encrypted for (or value is damaged). */
	public static String decrypt(String value, String identity) throws GeneralSecurityException {
		if (!isEncrypted(value)) {
			throw new GeneralSecurityException("Not an encrypted value");
		}
		byte[] encrypted;
		try {
			encrypted = Base64.getDecoder().decode(value.substring(ENCRYPTED_PREFIX.length()));
		} catch (IllegalArgumentException e) {
			throw new GeneralSecurityException("Damaged encrypted value", e);
		}
		RecipientStanzaReader reader = X25519RecipientStanzaReaderFactory.newRecipientStanzaReader(identity);
		try (ReadableByteChannel channel = new StandardDecryptingChannelFactory()
				.newDecryptingChannel(Channels.newChannel(new ByteArrayInputStream(encrypted)), List.of(reader))) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ByteBuffer buffer = ByteBuffer.allocate(4096);
			while (channel.read(buffer) != -1) {
				buffer.flip();
				out.write(buffer.array(), 0, buffer.limit());
				buffer.clear();
			}
			return out.toString(StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new GeneralSecurityException("Failed to decrypt credential", e);
		}
	}
}
