package online.selfieproxy.identityprovider.domain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Persisted list of non-admin Users -- login-only identities that can
 * authenticate against any exposed server protected with single sign on but never the portal
 * (see User, and the is_admin claim gate in selfieproxy-reverseproxy's
 * oidc_auth.go). Mirrors AdminUserStore's persist-to-JSON/lock pattern, but
 * over a list instead of a singleton, and with no bootstrap event: the file
 * simply doesn't exist until the first user is added, so a missing file
 * means "no users yet", not corruption -- unlike AdminUserStore, whose
 * existence is guaranteed by its own bootstrap.
 *
 * Uniqueness against the admin's own username is a cross-store concern InternalUsersController
 * checks first, since this store has no visibility into AdminUserStore. Uniqueness of usernames and
 * emails *within this store* is enforced right here, inside the same synchronized read-modify-write,
 * so that two concurrent requests (a double form submit, two open tabs) can't both get the same
 * name: add()/update() throw TakenException.
 */
@Component
public class UserStore {

	private final Path path;
	/** FAIL_ON_NULL_FOR_PRIMITIVES off: records written before User.disabled existed lack it, which must read as false. */
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.enable(SerializationFeature.INDENT_OUTPUT)
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.build();
	private final Object lock = new Object();

	public UserStore(@Value("${users.store-path}") String path) {
		this.path = Path.of(path);
	}

	public List<User> list() {
		synchronized (lock) {
			return readAll();
		}
	}

	public Optional<User> find(String username) {
		synchronized (lock) {
			return find(readAll(), username);
		}
	}

	/** By User.id. */
	public Optional<User> findById(String id) {
		synchronized (lock) {
			return readAll().stream().filter(u -> u.id().equals(id)).findFirst();
		}
	}

	/** By username, or else by email, ignoring case: both are accepted on the login page. */
	public Optional<User> findByLogin(String usernameOrEmail) {
		synchronized (lock) {
			List<User> all = readAll();
			return find(all, usernameOrEmail)
					.or(() -> all.stream().filter(u -> usernameOrEmail.equalsIgnoreCase(u.email())).findFirst());
		}
	}

	/** @throws TakenException if the username or email is already used by another user. */
	public void add(User user) {
		synchronized (lock) {
			List<User> all = readAll();
			checkFree(all, null, user);
			all.add(user.id() == null ? user.withId(newId()) : user);
			writeAll(all);
		}
	}

	/**
	 * Applies a change to one user, in one write. Does nothing if there is no such user.
	 * @throws TakenException if the changed username or email is already used by another user; nothing is changed then.
	 */
	public void update(String username, UnaryOperator<User> change) {
		synchronized (lock) {
			List<User> all = readAll();
			Optional<User> existing = find(all, username);
			if (existing.isEmpty()) {
				return;
			}
			User changed = change.apply(existing.get());
			checkFree(all, username, changed);
			all.replaceAll(u -> u.username().equals(username) ? changed : u);
			writeAll(all);
		}
	}

	/** @throws TakenException if newUsername is already used by a different user. */
	public void rename(String oldUsername, String newUsername) {
		update(oldUsername, u -> u.withUsername(newUsername));
	}

	/** Also drops an imported Keycloak hash: the new password replaces it. */
	public void updatePassword(String username, String newPasswordHash) {
		update(username, u -> u.withCredentials(newPasswordHash, null));
	}

	/**
	 * Replaces an imported Keycloak hash with bcryptHash, after the password was checked against it.
	 * Returns the bcrypt hash now stored: the existing one if a concurrent login already migrated
	 * this user, so the caller's session matches the store either way.
	 */
	public Optional<String> migrateLegacyToBcrypt(String username, String bcryptHash) {
		synchronized (lock) {
			Optional<User> user = find(username);
			if (user.isEmpty()) {
				return Optional.empty();
			}
			if (!user.get().hasLegacyPassword()) {
				return Optional.ofNullable(user.get().passwordHash());
			}
			updatePassword(username, bcryptHash);
			return Optional.of(bcryptHash);
		}
	}

	public void setDisabled(String username, boolean disabled) {
		update(username, u -> u.withDisabled(disabled));
	}

	public void recordLogin(String username, Instant at) {
		update(username, u -> u.withLastLoginAt(at));
	}

	/** The username or email is already used by another user. The message is shown to the admin. */
	public static class TakenException extends IllegalStateException {

		public TakenException(String message) {
			super(message);
		}
	}

	private static Optional<User> find(List<User> all, String username) {
		return all.stream().filter(u -> u.username().equals(username)).findFirst();
	}

	/**
	 * A username may not be another user's email either, or the other way round: logging in with it would be
	 * ambiguous. A user's own username and email may be the same.
	 */
	private static void checkFree(List<User> all, String currentUsername, User candidate) {
		for (User other : all) {
			if (other.username().equals(currentUsername)) {
				continue;
			}
			if (other.username().equals(candidate.username()) || candidate.username().equalsIgnoreCase(other.email())) {
				throw new TakenException("That user name is already in use.");
			}
			if (candidate.email() != null && (candidate.email().equalsIgnoreCase(other.email())
					|| candidate.email().equalsIgnoreCase(other.username()))) {
				throw new TakenException("That email address is already in use.");
			}
		}
	}

	public void remove(String username) {
		synchronized (lock) {
			List<User> all = readAll();
			all.removeIf(u -> u.username().equals(username));
			writeAll(all);
		}
	}

	/** Makes exactly these users the members of the group. Returns the ones who were added or taken out. */
	public List<String> setGroupMembers(String groupId, Collection<String> usernames) {
		synchronized (lock) {
			List<User> all = readAll();
			List<String> changed = new ArrayList<>();
			all.replaceAll(u -> {
				boolean member = usernames.contains(u.username());
				if (member == u.groups().contains(groupId)) {
					return u;
				}
				changed.add(u.username());
				List<String> groups = new ArrayList<>(u.groups());
				if (member) {
					groups.add(groupId);
				} else {
					groups.remove(groupId);
				}
				return u.withGroups(groups);
			});
			if (!changed.isEmpty()) {
				writeAll(all);
			}
			return changed;
		}
	}

	/** Takes everyone out of a removed group. */
	public void removeGroup(String groupId) {
		synchronized (lock) {
			List<User> all = readAll();
			if (all.stream().noneMatch(u -> u.groups().contains(groupId))) {
				return;
			}
			all.replaceAll(u -> u.withGroups(u.groups().stream().filter(id -> !id.equals(groupId)).toList()));
			writeAll(all);
		}
	}

	private List<User> readAll() {
		if (!Files.exists(path)) {
			return new ArrayList<>();
		}
		JavaType listType = objectMapper.getTypeFactory().constructCollectionType(ArrayList.class, User.class);
		List<User> all;
		try {
			all = objectMapper.readValue(path.toFile(), listType);
		} catch (Exception e) {
			throw new IllegalStateException("Failed to read " + path, e);
		}
		// Written before users had an id.
		if (all.stream().anyMatch(u -> u.id() == null)) {
			all.replaceAll(u -> u.id() == null ? u.withId(newId()) : u);
			writeAll(all);
		}
		return all;
	}

	private static String newId() {
		return UUID.randomUUID().toString();
	}

	private void writeAll(List<User> all) {
		try {
			Files.createDirectories(path.getParent());
			objectMapper.writeValue(path.toFile(), all);
		} catch (IOException e) {
			throw new IllegalStateException("Failed to write " + path, e);
		}
	}
}
