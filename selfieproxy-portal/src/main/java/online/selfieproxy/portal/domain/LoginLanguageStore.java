package online.selfieproxy.portal.domain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The languages the admin added for the login pages, by language code (LoginLanguages), in
 * data/selfieproxy/login-languages.json. Never one that is part of Selfie Proxy (BuiltInLanguages): if a new
 * version comes with a language that was added before, its own one is used and the added one is ignored. Also read by selfieproxy-identity-provider (its own LoginLanguages) over the shared /data
 * volume, which is why a save replaces the file in one step. A file that can't be read is an error here,
 * never overwritten.
 */
@Component
public class LoginLanguageStore {

	private final Path filePath;
	private final BuiltInLanguages builtInLanguages;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.enable(SerializationFeature.INDENT_OUTPUT)
			.build();
	private final Object lock = new Object();

	public LoginLanguageStore(@Value("${selfieproxy.login-languages-path}") String path, BuiltInLanguages builtInLanguages) {
		this.builtInLanguages = builtInLanguages;
		this.filePath = Path.of(path);
	}

	/** By English name. */
	public Map<String, LoginLanguageText> list() {
		Map<String, LoginLanguageText> stored = read();
		Map<String, LoginLanguageText> languages = new LinkedHashMap<>();
		LoginLanguages.all().stream()
				.filter(language -> stored.containsKey(language.code()) && !builtInLanguages.contains(language.code()))
				.forEach(language -> languages.put(language.code(), stored.get(language.code())));
		return languages;
	}

	/** Null if the language wasn't added. */
	public LoginLanguageText find(String code) {
		return list().get(code);
	}

	public void save(String code, LoginLanguageText text) {
		if (builtInLanguages.contains(code)) {
			throw new IllegalArgumentException(LoginLanguages.label(code) + " is part of Selfie Proxy and cannot be changed.");
		}
		synchronized (lock) {
			Map<String, LoginLanguageText> stored = read();
			stored.put(code, text);
			write(stored);
		}
	}

	public void delete(String code) {
		synchronized (lock) {
			Map<String, LoginLanguageText> stored = read();
			if (stored.remove(code) != null) {
				write(stored);
			}
		}
	}

	private Map<String, LoginLanguageText> read() {
		synchronized (lock) {
			if (!Files.exists(filePath)) {
				return new TreeMap<>();
			}
			try {
				return new TreeMap<>(objectMapper.readValue(filePath.toFile(), new TypeReference<Map<String, LoginLanguageText>>() {
				}));
			} catch (Exception e) {
				throw new IllegalStateException("Failed to read " + filePath, e);
			}
		}
	}

	private void write(Map<String, LoginLanguageText> languages) {
		Path temporary = filePath.resolveSibling(filePath.getFileName() + ".tmp");
		try {
			Files.createDirectories(filePath.toAbsolutePath().getParent());
			Files.write(temporary, objectMapper.writeValueAsBytes(languages));
			Files.move(temporary, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			throw new IllegalStateException("Failed to write " + filePath, e);
		}
	}
}
