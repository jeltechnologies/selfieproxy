package online.selfieproxy.portal.domain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The login pages the admin made, in data/selfieproxy/login-pages.json. Also read by
 * selfieproxy-identity-provider (LoginPages) over the shared /data volume, which is why a save replaces
 * the file in one step. A file that can't be read is an error here, never overwritten.
 */
@Component
public class LoginPageStore {

	private final Path filePath;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.enable(SerializationFeature.INDENT_OUTPUT)
			.build();
	private final Object lock = new Object();

	public LoginPageStore(@Value("${selfieproxy.login-pages-path}") String path) {
		this.filePath = Path.of(path);
	}

	public static String newId() {
		return UUID.randomUUID().toString().replace("-", "");
	}

	/** By name. */
	public List<LoginPage> list() {
		synchronized (lock) {
			if (!Files.exists(filePath)) {
				return List.of();
			}
			try {
				List<LoginPage> pages = objectMapper.readValue(filePath.toFile(), new TypeReference<>() {
				});
				return pages.stream().sorted(Comparator.comparing(LoginPage::name, String.CASE_INSENSITIVE_ORDER)).toList();
			} catch (Exception e) {
				throw new IllegalStateException("Failed to read " + filePath, e);
			}
		}
	}

	/** Null if there is none. */
	public LoginPage find(String id) {
		return list().stream().filter(page -> page.id().equals(id)).findFirst().orElse(null);
	}

	public LoginPage findByName(String name) {
		return list().stream().filter(page -> page.name().equalsIgnoreCase(name)).findFirst().orElse(null);
	}

	/** id is that of the login page being edited, null for a new one. */
	public boolean nameInUse(String name, String id) {
		LoginPage other = findByName(name);
		return LoginPage.DEFAULT_NAME.equalsIgnoreCase(name) || (other != null && !other.id().equals(id));
	}

	public void save(LoginPage page) {
		synchronized (lock) {
			List<LoginPage> pages = new ArrayList<>(list());
			pages.removeIf(other -> other.id().equals(page.id()));
			pages.add(page);
			write(pages);
		}
	}

	public void delete(String id) {
		synchronized (lock) {
			List<LoginPage> pages = new ArrayList<>(list());
			if (pages.removeIf(page -> page.id().equals(id))) {
				write(pages);
			}
		}
	}

	private void write(List<LoginPage> pages) {
		Path temporary = filePath.resolveSibling(filePath.getFileName() + ".tmp");
		try {
			Files.createDirectories(filePath.toAbsolutePath().getParent());
			Files.write(temporary, objectMapper.writeValueAsBytes(pages));
			Files.move(temporary, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			throw new IllegalStateException("Failed to write " + filePath, e);
		}
	}
}
