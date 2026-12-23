package online.selfieproxy.identityprovider.domain;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The language a visitor sees: the first one their browser prefers that Selfie Proxy has or the admin added in
 * the portal, or its general variant ("nl" for "nl-SR"), or else English. A user's own "locale" attribute doesn't count.
 *
 * The languages of Selfie Proxy itself are in login-languages.json in this JAR, read once at startup. Those the
 * admin added are in the file of the same name that selfieproxy-portal writes, read again on every call so that a
 * change shows immediately; a problem with it only costs those languages, never the login. They can't replace
 * a language of Selfie Proxy itself.
 */
@Component
public class LoginLanguages {

	private static final Logger log = LoggerFactory.getLogger(LoginLanguages.class);

	private static final String ENGLISH = "en";
	private static final Set<String> RIGHT_TO_LEFT = Set.of("ar", "ckb", "dv", "fa", "he", "ps", "sd", "ug", "ur", "yi");

	private final Path filePath;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.build();

	private final List<BuiltIn> builtIn;
	private final Map<String, LoginText> builtInTexts = new LinkedHashMap<>();

	public LoginLanguages(@Value("${selfieproxy.login-languages-path}") String path) {
		this.filePath = Path.of(path);
		try (InputStream in = LoginLanguages.class.getResourceAsStream("/login-languages.json")) {
			this.builtIn = List.copyOf(objectMapper.readValue(in, new TypeReference<List<BuiltIn>>() {
			}));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		builtIn.forEach(language -> language.locales().forEach(locale -> builtInTexts.put(locale, language.text())));
	}

	/** A language that is part of Selfie Proxy: its English name and the locales it is used for. */
	public record BuiltIn(String name, List<String> locales, LoginText text) {
	}

	/** direction is that of the HTML dir attribute. */
	public record Language(String code, String direction, LoginText text) {
	}

	/** acceptLanguage, the browser's header, may be null. */
	public Language choose(String acceptLanguage) {
		Map<String, LoginText> texts = new LinkedHashMap<>(read());
		texts.putAll(builtInTexts);
		String code = code(texts.keySet(), acceptLanguage);
		LoginText text = texts.get(code);
		LoginText english = builtInTexts.get(ENGLISH);
		return new Language(code, RIGHT_TO_LEFT.contains(code.split("-")[0]) ? "rtl" : "ltr",
				text == null ? english : text.withoutGaps(english));
	}

	/** By English name. */
	public List<BuiltIn> builtIn() {
		return builtIn;
	}

	private Map<String, LoginText> read() {
		try {
			return !Files.exists(filePath) ? Map.of()
					: objectMapper.readValue(filePath.toFile(), new TypeReference<Map<String, LoginText>>() {
					});
		} catch (Exception e) {
			log.warn("Failed to read {}, only the languages of Selfie Proxy itself can be shown", filePath, e);
			return Map.of();
		}
	}

	private static String code(Set<String> available, String acceptLanguage) {
		for (Locale.LanguageRange range : preferences(acceptLanguage)) {
			for (String wanted : range.getWeight() > 0 ? variants(range.getRange()) : List.<String>of()) {
				for (String code : available) {
					if (code.equalsIgnoreCase(wanted)) {
						return code;
					}
				}
			}
		}
		return ENGLISH;
	}

	/** From exact to general, eg. zh-hant-tw, zh-TW (so not Simplified Chinese), zh-hant, zh. */
	private static List<String> variants(String range) {
		List<String> variants = new ArrayList<>();
		variants.add(range);
		Locale locale = Locale.forLanguageTag(range);
		if (!locale.getCountry().isEmpty()) {
			variants.add(locale.getLanguage() + "-" + locale.getCountry());
		}
		for (int end = range.lastIndexOf('-'); end > 0; end = range.lastIndexOf('-', end - 1)) {
			variants.add(range.substring(0, end));
		}
		return variants;
	}

	/** Most preferred first. */
	private static List<Locale.LanguageRange> preferences(String acceptLanguage) {
		if (acceptLanguage == null || acceptLanguage.isBlank()) {
			return List.of();
		}
		try {
			return Locale.LanguageRange.parse(acceptLanguage);
		} catch (IllegalArgumentException e) {
			return List.of();
		}
	}
}
