package online.selfieproxy.identityprovider.domain;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import online.selfieproxy.identityprovider.domain.AuthorizationService.PendingAuthorization;

/**
 * Which login page a visitor gets, and the name in its heading. The admin chooses both per server in the
 * portal, the name being the server's address if there is none. Everything else (the portal, the console, an
 * unknown domain) is "Selfie Proxy" on the built-in Default login page, which is also shown if the chosen one
 * no longer exists. An OIDC client (ProgramStore) gets those of the server that uses it, or
 * else the Default login page with its client ID. The texts are in the visitor's language (LoginLanguages).
 *
 * Read-only view of servers.json and login-pages.json, which selfieproxy-portal writes, read again on every
 * call so that a change shows immediately. Everything shown comes from those files, never from the request,
 * which anyone can make up. A problem with them must never block a login, so it only costs the login page.
 */
@Component
public class LoginPages {

	private static final Logger log = LoggerFactory.getLogger(LoginPages.class);

	private static final String DEFAULT_NAME = "Selfie Proxy";
	private static final Pattern IMAGE_FILENAME = Pattern.compile("[A-Za-z0-9]+-(light|dark)\\.(png|jpg|gif|webp)");

	private static final Page DEFAULT_PAGE = new Page(null, true, true, null, null);

	private final LoginLanguages languages;
	private final ProgramStore programStore;
	private final Path serversPath;
	private final Path pagesPath;
	private final Path imagesDir;
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.build();

	public LoginPages(LoginLanguages languages, ProgramStore programStore, @Value("${selfieproxy.servers-path}") String serversPath,
			@Value("${selfieproxy.login-pages-path}") String pagesPath,
			@Value("${selfieproxy.login-page-images-path}") String imagesPath) {
		this.languages = languages;
		this.programStore = programStore;
		this.serversPath = Path.of(serversPath);
		this.pagesPath = Path.of(pagesPath);
		this.imagesDir = Path.of(imagesPath);
	}

	/** pending and acceptLanguage, the browser's header, may be null. */
	public LoginPageView forAuthorization(PendingAuthorization pending, String acceptLanguage) {
		if (pending == null) {
			return forDomain(null, acceptLanguage);
		}
		return pending.programId() != null ? forProgram(pending.programId(), pending.redirectUri(), acceptLanguage)
				: view(choice(pending.loginDomain(), pending.loginException()), acceptLanguage);
	}

	/** address: where the browser goes back to, which tells the servers apart if several use this client. May be null. */
	public LoginPageView forProgram(String programId, String address, String acceptLanguage) {
		String name = DEFAULT_NAME;
		try {
			ProgramUse use = useOf(programId, address);
			if (use != null) {
				return view(choice(use.domain(), use.exception()), acceptLanguage);
			}
			name = programStore.find(programId).map(Program::clientId).orElse(DEFAULT_NAME);
		} catch (Exception e) {
			log.warn("Could not read the login page of an OIDC client, showing the default one", e);
		}
		return view(new Choice(name, DEFAULT_PAGE), acceptLanguage);
	}

	/** The server that uses the client, or the exception of one, null without any. */
	private ProgramUse useOf(String programId, String address) {
		List<ProgramUse> uses = new ArrayList<>();
		servers().entrySet().stream().sorted(Map.Entry.comparingByKey()).filter(entry -> entry.getValue().web() != null).forEach(entry -> {
			WebEntry web = entry.getValue().web();
			if ("SSO".equals(web.authMethod()) && programId.equals(web.oidcClientId())) {
				uses.add(new ProgramUse(entry.getKey(), null));
			}
			if (web.authExceptions() != null) {
				web.authExceptions().stream()
						.filter(exception -> "SSO".equals(exception.authMethod()) && programId.equals(exception.oidcClientId()))
						.forEach(exception -> uses.add(new ProgramUse(entry.getKey(), exception.path())));
			}
		});
		String host = address == null ? null : UriComponentsBuilder.fromUriString(address).build().getHost();
		return uses.stream().filter(use -> use.domain().equalsIgnoreCase(host)).findFirst()
				.orElse(uses.isEmpty() ? null : uses.getFirst());
	}

	/** exception: its path, null for the server itself. */
	private record ProgramUse(String domain, String exception) {
	}

	private Map<String, ServerEntry> servers() {
		return Files.exists(serversPath) ? objectMapper.readValue(serversPath.toFile(), new TypeReference<>() {
		}) : Map.of();
	}

	public LoginPageView forDomain(String domain, String acceptLanguage) {
		return view(choice(domain, null), acceptLanguage);
	}

	private LoginPageView view(Choice choice, String acceptLanguage) {
		Page page = choice.page();
		LoginLanguages.Language language = languages.choose(acceptLanguage);
		return new LoginPageView(language.code(), language.direction(), page.logoEnabled(), page.footerEnabled(),
				choice.name(), language.text(),
				backgroundUrl(page.id(), "light", page.backgroundLightFilename()),
				backgroundUrl(page.id(), "dark", page.backgroundDarkFilename()));
	}

	/** The image of a login page for mode "light" or "dark", null if there is none. */
	public Path background(String id, String mode) {
		try {
			Page page = page(id);
			String filename = "light".equals(mode) ? page.backgroundLightFilename()
					: "dark".equals(mode) ? page.backgroundDarkFilename() : null;
			if (filename == null || !IMAGE_FILENAME.matcher(filename).matches()) {
				return null;
			}
			Path file = imagesDir.resolve(filename);
			return Files.isRegularFile(file) ? file : null;
		} catch (Exception e) {
			log.warn("Could not read the background image of a login page", e);
			return null;
		}
	}

	private Choice choice(String domain, String exception) {
		String name = DEFAULT_NAME;
		try {
			if (domain != null) {
				for (Map.Entry<String, ServerEntry> entry : servers().entrySet()) {
					WebEntry web = entry.getKey().equalsIgnoreCase(domain) ? entry.getValue().web() : null;
					Login login = web == null ? null : web.login(exception);
					if (login != null) {
						name = name(entry.getKey(), entry.getValue(), login);
						return new Choice(name, page(login.loginPageId()));
					}
				}
			}
		} catch (Exception e) {
			log.warn("Could not read the login page, showing the default one", e);
		}
		return new Choice(name, DEFAULT_PAGE);
	}

	/** The name set by the admin, or else the subdomain, or the domain for a server without a subdomain. */
	private static String name(String fqdn, ServerEntry server, Login login) {
		String name = login.loginPageName();
		if (name != null && !name.isBlank()) {
			return name;
		}
		return server.subdomain() == null || server.subdomain().isBlank() ? fqdn : server.subdomain();
	}

	private Page page(String id) {
		if (id == null || !Files.exists(pagesPath)) {
			return DEFAULT_PAGE;
		}
		List<Page> pages = objectMapper.readValue(pagesPath.toFile(), new TypeReference<>() {
		});
		return pages.stream().filter(page -> id.equals(page.id())).findFirst().orElse(DEFAULT_PAGE);
	}

	private static String backgroundUrl(String id, String mode, String filename) {
		return id == null || filename == null || !IMAGE_FILENAME.matcher(filename).matches() ? null
				: "/login-page/" + id + "/background/" + mode;
	}

	private record ServerEntry(String subdomain, WebEntry web) {
	}

	private record WebEntry(String authMethod, String loginPageId, String loginPageName, String oidcClientId,
			List<ExceptionEntry> authExceptions) {

		/**
		 * That of the exception, or else the server's own. Without either, eg. on the logout page of a
		 * server that is only partly protected, that of the first exception with a login. Null if there is no login.
		 */
		Login login(String exception) {
			List<ExceptionEntry> logins = authExceptions == null ? List.of()
					: authExceptions.stream().filter(entry -> "SSO".equals(entry.authMethod())).toList();
			for (ExceptionEntry entry : logins) {
				if (entry.path() != null && entry.path().equals(exception)) {
					return new Login(entry.loginPageId(), entry.loginPageName());
				}
			}
			if ("SSO".equals(authMethod)) {
				return new Login(loginPageId, loginPageName);
			}
			return logins.isEmpty() ? null : new Login(logins.getFirst().loginPageId(), logins.getFirst().loginPageName());
		}
	}

	private record ExceptionEntry(String path, String authMethod, String loginPageId, String loginPageName, String oidcClientId) {
	}

	private record Login(String loginPageId, String loginPageName) {
	}

	private record Choice(String name, Page page) {
	}

	private record Page(String id, boolean logoEnabled, boolean footerEnabled, String backgroundLightFilename,
			String backgroundDarkFilename) {
	}
}
