package online.selfieproxy.identityprovider.domain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** The OIDC clients. No file means none yet. */
@Component
public class ProgramStore {

	private static final Pattern CLIENT_ID = Pattern.compile("[A-Za-z0-9._:/@-]{1,100}");

	private final Path path;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.enable(SerializationFeature.INDENT_OUTPUT)
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.build();
	private final Object lock = new Object();

	public ProgramStore(@Value("${programs.store-path}") String path) {
		this.path = Path.of(path);
	}

	/** By client ID. */
	public List<Program> list() {
		synchronized (lock) {
			List<Program> all = readAll();
			all.sort(Comparator.comparing(Program::clientId, String.CASE_INSENSITIVE_ORDER));
			return all;
		}
	}

	public Optional<Program> find(String id) {
		synchronized (lock) {
			return readAll().stream().filter(p -> p.id().equals(id)).findFirst();
		}
	}

	public Optional<Program> findByClientId(String clientId) {
		synchronized (lock) {
			return readAll().stream().filter(p -> p.clientId().equals(clientId)).findFirst();
		}
	}

	/**
	 * Adds a program, or changes the one with its id. A program without an id gets a new one.
	 * @throws InvalidProgramException if it can't be used like this.
	 */
	public Program save(Program program) {
		synchronized (lock) {
			List<Program> all = readAll();
			Program valid = valid(all, program);
			all.removeIf(p -> p.id().equals(valid.id()));
			all.add(valid);
			writeAll(all);
			return valid;
		}
	}

	public void remove(String id) {
		synchronized (lock) {
			List<Program> all = readAll();
			if (all.removeIf(p -> p.id().equals(id))) {
				writeAll(all);
			}
		}
	}

	/** Takes a removed user group off every program. */
	public void removeGroup(String groupId) {
		synchronized (lock) {
			List<Program> all = readAll();
			if (all.stream().anyMatch(p -> p.groups().contains(groupId))) {
				all.replaceAll(p -> p.withoutGroup(groupId));
				writeAll(all);
			}
		}
	}

	/** The message is shown to the admin. */
	public static class InvalidProgramException extends IllegalArgumentException {

		public InvalidProgramException(String message) {
			super(message);
		}
	}

	/** Without the fields that mean nothing for its type. */
	private static Program valid(List<Program> all, Program program) {
		String clientId = UserProfiles.blankToNull(program.clientId());
		ProgramType type = program.type();
		if (clientId == null) {
			throw new InvalidProgramException("Enter a client ID.");
		}
		if (type == null) {
			throw new InvalidProgramException("Select a type.");
		}
		if (!CLIENT_ID.matcher(clientId).matches()) {
			throw new InvalidProgramException("The client ID may only contain letters, digits and . _ : / @ -");
		}
		List<Program> others = all.stream().filter(p -> !p.id().equals(program.id())).toList();
		if (clientId.equalsIgnoreCase(Program.BORINGPROXY_CLIENT_ID) || others.stream().anyMatch(p -> p.clientId().equalsIgnoreCase(clientId))) {
			throw new InvalidProgramException("That client ID is already in use.");
		}
		if (type.hasSecret() && program.secretHash() == null) {
			throw new InvalidProgramException("Enter a client secret.");
		}
		List<String> redirectUris = type.hasUsers() ? addresses(program.redirectUris()) : List.of();
		if (type.hasUsers() && redirectUris.isEmpty()) {
			throw new InvalidProgramException("Enter a redirect address.");
		}
		String id = program.id() == null ? UUID.randomUUID().toString() : program.id();
		return new Program(id, clientId, type, type == ProgramType.WEBSITE && program.serviceLogin(),
				type.hasSecret() ? program.secretHash() : null, type.hasSecret() ? program.encryptedSecret() : null,
				redirectUris, type.hasUsers() ? addresses(program.postLogoutUris()) : List.of(),
				type.hasUsers() ? program.groups().stream().distinct().toList() : List.of(),
				type.hasUsers() ? UserProfiles.blankToNull(program.loginPageId()) : null,
				type.hasUsers() ? UserProfiles.blankToNull(program.loginPageName()) : null);
	}

	private static List<String> addresses(List<String> entered) {
		try {
			return entered.stream().filter(address -> !address.isBlank())
					.map(address -> RedirectAddress.parse(address).toString()).distinct().toList();
		} catch (IllegalArgumentException e) {
			throw new InvalidProgramException(e.getMessage());
		}
	}

	private List<Program> readAll() {
		if (!Files.exists(path)) {
			return new ArrayList<>();
		}
		JavaType listType = objectMapper.getTypeFactory().constructCollectionType(ArrayList.class, Program.class);
		try {
			return objectMapper.readValue(path.toFile(), listType);
		} catch (Exception e) {
			throw new IllegalStateException("Failed to read " + path, e);
		}
	}

	private void writeAll(List<Program> all) {
		try {
			Path directory = path.toAbsolutePath().getParent();
			Files.createDirectories(directory);
			Path temporary = Files.createTempFile(directory, "connected-programs", ".tmp");
			try {
				objectMapper.writeValue(temporary.toFile(), all);
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} finally {
				Files.deleteIfExists(temporary);
			}
		} catch (IOException e) {
			throw new IllegalStateException("Failed to write " + path, e);
		}
	}
}
