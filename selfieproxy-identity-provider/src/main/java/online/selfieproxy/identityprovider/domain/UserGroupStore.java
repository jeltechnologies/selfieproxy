package online.selfieproxy.identityprovider.domain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** The user groups, except the built-in Administrators. No file means no groups yet. Who is in a group is up to User.groups. */
@Component
public class UserGroupStore {

	private final Path path;
	private final ObjectMapper objectMapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
	private final Object lock = new Object();

	public UserGroupStore(@Value("${users.groups-store-path}") String path) {
		this.path = Path.of(path);
	}

	/** By name. */
	public List<UserGroup> list() {
		synchronized (lock) {
			List<UserGroup> all = readAll();
			all.sort(Comparator.comparing(UserGroup::name, String.CASE_INSENSITIVE_ORDER));
			return all;
		}
	}

	/** @throws InvalidNameException if the name is empty or already used. */
	public UserGroup add(String name) {
		synchronized (lock) {
			List<UserGroup> all = readAll();
			UserGroup group = new UserGroup(UUID.randomUUID().toString(), validName(all, null, name));
			all.add(group);
			writeAll(all);
			return group;
		}
	}

	/**
	 * Returns whether there is such a group.
	 * @throws InvalidNameException if the name is empty or already used by another group.
	 */
	public boolean rename(String id, String name) {
		synchronized (lock) {
			List<UserGroup> all = readAll();
			if (all.stream().noneMatch(g -> g.id().equals(id))) {
				return false;
			}
			UserGroup renamed = new UserGroup(id, validName(all, id, name));
			all.replaceAll(g -> g.id().equals(id) ? renamed : g);
			writeAll(all);
			return true;
		}
	}

	public void remove(String id) {
		synchronized (lock) {
			List<UserGroup> all = readAll();
			if (all.removeIf(g -> g.id().equals(id))) {
				writeAll(all);
			}
		}
	}

	/**
	 * For a group in a configuration export: the group here with the same id, or else the same name, or else
	 * a new one with that id.
	 * @throws InvalidNameException if a new one would have an unusable id or name.
	 */
	public UserGroup findOrAdd(String id, String name) {
		synchronized (lock) {
			List<UserGroup> all = readAll();
			Optional<UserGroup> existing = all.stream().filter(g -> g.id().equals(id)).findFirst()
					.or(() -> all.stream().filter(g -> name != null && g.name().equalsIgnoreCase(name.trim())).findFirst());
			if (existing.isPresent()) {
				return existing.get();
			}
			// boringproxy receives the ids as one text with a line for each.
			if (id == null || !id.matches("[A-Za-z0-9-]{1,64}")) {
				throw new InvalidNameException("Invalid user group.");
			}
			UserGroup group = new UserGroup(id, validName(all, null, name));
			all.add(group);
			writeAll(all);
			return group;
		}
	}

	/** The message is shown to the admin. */
	public static class InvalidNameException extends IllegalArgumentException {

		public InvalidNameException(String message) {
			super(message);
		}
	}

	private static String validName(List<UserGroup> all, String ownId, String name) {
		String trimmed = UserProfiles.blankToNull(name);
		if (trimmed == null) {
			throw new InvalidNameException("Enter a name.");
		}
		if (trimmed.equalsIgnoreCase(UserGroup.ADMINISTRATORS)
				|| all.stream().anyMatch(g -> !g.id().equals(ownId) && g.name().equalsIgnoreCase(trimmed))) {
			throw new InvalidNameException("That name is already in use.");
		}
		return trimmed;
	}

	private List<UserGroup> readAll() {
		if (!Files.exists(path)) {
			return new ArrayList<>();
		}
		JavaType listType = objectMapper.getTypeFactory().constructCollectionType(ArrayList.class, UserGroup.class);
		try {
			return objectMapper.readValue(path.toFile(), listType);
		} catch (Exception e) {
			throw new IllegalStateException("Failed to read " + path, e);
		}
	}

	private void writeAll(List<UserGroup> all) {
		try {
			Files.createDirectories(path.getParent());
			objectMapper.writeValue(path.toFile(), all);
		} catch (IOException e) {
			throw new IllegalStateException("Failed to write " + path, e);
		}
	}
}
