package online.selfieproxy.identityprovider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import online.selfieproxy.identityprovider.domain.LoginLanguages;
import online.selfieproxy.identityprovider.domain.LoginText;
import online.selfieproxy.identityprovider.domain.Program;
import online.selfieproxy.identityprovider.domain.ProgramStore;
import online.selfieproxy.identityprovider.domain.ProgramType;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserStore;

/** Which login page is shown in which language, and that a problem with the files never blocks a login. */
@SpringBootTest
@AutoConfigureMockMvc
class LoginPagesTest {

	private static final String REDIRECT_URI = "https://proxylistener.example.com/oidc/callback";

	@TempDir
	private static Path tempDir;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("admin-portal.bootstrap-password", () -> "bootstrap-password");
		registry.add("admin-portal.user-store-path", () -> tempDir.resolve("admin-user.json").toString());
		registry.add("users.store-path", () -> tempDir.resolve("users.json").toString());
		registry.add("programs.store-path", () -> tempDir.resolve("connected-programs.json").toString());
		registry.add("users.groups-store-path", () -> tempDir.resolve("user-groups.json").toString());
		registry.add("sso.client-redirect-uri", () -> REDIRECT_URI);
		registry.add("sso.primary-domain", () -> "example.com");
		registry.add("sso.signing-key-path", () -> tempDir.resolve("key.pem").toString());
		registry.add("sso.session-store-path", () -> tempDir.resolve("login-sessions.json").toString());
		registry.add("internal-api.token-path", () -> tempDir.resolve("token").toString());
		registry.add("internal-api.port", () -> "0");
		registry.add("selfieproxy.login-pages-path", () -> tempDir.resolve("login-pages.json").toString());
		registry.add("selfieproxy.login-page-images-path", () -> tempDir.resolve("login-pages").toString());
		registry.add("selfieproxy.login-languages-path", () -> tempDir.resolve("login-languages.json").toString());
		registry.add("selfieproxy.servers-path", () -> tempDir.resolve("servers.json").toString());
	}

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private LoginLanguages loginLanguages;
	@Autowired
	private UserStore userStore;
	@Autowired
	private ProgramStore programStore;
	@Autowired
	private PasswordEncoder passwordEncoder;

	@BeforeEach
	void files() throws Exception {
		Files.writeString(tempDir.resolve("servers.json"), """
				{
				  "archive.example.com": {"subdomain": "archive", "web": {"port": 80, "authMethod": "SSO", "loginPageId": "family", "loginPageName": "Family archive"}},
				  "plain.example.com": {"subdomain": "plain", "web": {"authMethod": "SSO"}},
				  "example.com": {"subdomain": "", "web": {"authMethod": "SSO"}},
				  "gone.example.com": {"subdomain": "gone", "web": {"authMethod": "SSO", "loginPageId": "gone"}},
				  "html.example.com": {"web": {"authMethod": "SSO", "loginPageId": "html", "loginPageName": "<b>Bold</b>"}},
				  "open.example.com": {"web": {"authMethod": "NONE", "loginPageId": "family", "loginPageName": "Open"}},
				  "partly.example.com": {"subdomain": "partly", "web": {"authMethod": "NONE", "loginPageName": "Unused", "authExceptions": [
				    {"path": "/api/*", "authMethod": "TOKEN", "loginPageName": "Unused"},
				    {"path": "/first/*", "authMethod": "SSO"},
				    {"path": "/family/*", "authMethod": "SSO", "loginPageId": "family", "loginPageName": "Family part"}]}},
				  "mixed.example.com": {"subdomain": "mixed", "web": {"authMethod": "SSO", "loginPageName": "Whole", "authExceptions": [
				    {"path": "/part/*", "authMethod": "SSO", "loginPageName": "Part"}]}},
				  "shop.example.com": {"subdomain": "shop", "web": {"authMethod": "SSO", "oidcClientId": "shop-id"}},
				  "photos.example.com": {"subdomain": "photos", "web": {"authMethod": "SSO", "oidcClientId": "shop-id", "loginPageId": "family", "loginPageName": "Our photos"}},
				  "camunda.example.com": {"subdomain": "camunda", "web": {"authMethod": "SSO", "loginPageName": "Whole", "authExceptions": [
				    {"path": "/a/*", "authMethod": "NONE", "oidcClientId": "optimize-id"},
				    {"path": "/optimize/*", "authMethod": "SSO", "loginPageName": "Optimize", "oidcClientId": "optimize-id"}]}},
				  "off.example.com": {"subdomain": "off", "web": {"authMethod": "NONE", "oidcClientId": "other-id"}},
				  "ssh.example.com": {"web": null}
				}
				""");
		Files.writeString(tempDir.resolve("login-pages.json"), """
				[
				  {"id": "family", "name": "Internal name", "logoEnabled": false, "footerEnabled": false,
				   "backgroundLightFilename": "family-light.png", "backgroundDarkFilename": "../key.pem"},
				  {"id": "html", "name": "H", "logoEnabled": true, "footerEnabled": true}
				]
				""");
		Files.writeString(tempDir.resolve("login-languages.json"), """
				{
				  "nl": {"welcome": "Changed"},
				  "nl-BE": {"welcome": "Changed"},
				  "cy": {"welcome": "Croeso i", "passwordLabel": " ", "protectedBy": "Diogelir <gan>"},
				  "he": {"welcome": "Hebrew"}
				}
				""");
		Files.createDirectories(tempDir.resolve("login-pages"));
		Files.writeString(tempDir.resolve("login-pages/family-light.png"), "image");
	}

	private String authorize(String domain) throws Exception {
		return authorize(domain, null);
	}

	private String authorize(String domain, String exception) throws Exception {
		var request = get("/authorize")
				.param("response_type", "code")
				.param("client_id", "selfieproxy")
				.param("redirect_uri", REDIRECT_URI)
				.param("code_challenge", "challenge")
				.param("code_challenge_method", "S256");
		if (domain != null) {
			request.param("login_domain", domain);
		}
		if (exception != null) {
			request.param("login_exception", exception);
		}
		return mockMvc.perform(request).andReturn().getResponse().getRedirectedUrl();
	}

	private String page(String url) throws Exception {
		return page(url, null);
	}

	private String page(String url, String acceptLanguage) throws Exception {
		var request = get(url);
		if (acceptLanguage != null) {
			request.header("Accept-Language", acceptLanguage);
		}
		return mockMvc.perform(request).andReturn().getResponse().getContentAsString();
	}

	private static void assertHeading(String heading, String page) {
		assertTrue(page.contains("<title>" + heading + "</title>"), page);
		assertTrue(page.contains("<span>" + heading + "</span>"), page);
	}

	private void assertDefault(String name, String domain) throws Exception {
		String page = page(authorize(domain), "nl");
		assertHeading("Welkom bij " + name, page);
		assertTrue(page.contains("class=\"brand-icon\""), page);
		assertTrue(page.contains("login-footer"), page);
		assertFalse(page.contains("--login-bg"), page);
		assertFalse(page.contains("slogan"), page);
		assertHeading("Welcome to " + name, page(authorize(domain)));
	}

	@Test
	void everythingWithoutALoginPageGetsTheDefaultOne() throws Exception {
		assertDefault("Selfie Proxy", null);
		assertDefault("Selfie Proxy", "selfieproxy.example.com");
		assertDefault("plain", "Plain.example.com");
		assertDefault("example.com", "example.com");
		assertDefault("gone", "gone.example.com");
		assertDefault("Selfie Proxy", "open.example.com");
		assertDefault("Selfie Proxy", "ssh.example.com");
	}

	@Test
	void theServersOwnLoginPageAndNameAreShown() throws Exception {
		String page = page(authorize("Archive.Example.com"));
		assertHeading("Welcome to Family archive", page);
		assertTrue(page.contains("--login-bg-light:url(/login-page/family/background/light);"), page);
		assertFalse(page.contains("--login-bg-dark"), page);
		assertFalse(page.contains("brand-icon"), page);
		assertFalse(page.contains("Protected by"), page);
		assertFalse(page.contains("Internal name"), page);
		assertHeading("Welcome to &lt;b&gt;Bold&lt;/b&gt;", page(authorize("html.example.com")));
	}

	private String clientPage(String clientId, String redirectUri) throws Exception {
		return page(mockMvc.perform(get("/authorize").param("response_type", "code").param("client_id", clientId)
				.param("redirect_uri", redirectUri)).andReturn().getResponse().getRedirectedUrl());
	}

	@Test
	void anOidcClientGetsTheLoginPageOfItsServer() throws Exception {
		List<String> addresses = List.of("https://*.example.com/*", "https://elsewhere.example.org/cb");
		programStore.save(new Program("shop-id", "shop-client", ProgramType.WEBSITE, false, "hash", null, addresses, List.of(), List.of()));
		programStore.save(new Program("other-id", "other-client", ProgramType.WEBSITE, false, "hash", null, addresses, List.of(), List.of()));

		programStore.save(new Program("optimize-id", "optimize-client", ProgramType.WEBSITE, false, "hash", null, addresses, List.of(), List.of()));

		assertHeading("Welcome to Optimize", clientPage("optimize-client", "https://camunda.example.com/optimize/cb"));
		String photos = clientPage("shop-client", "https://photos.example.com/cb");
		assertHeading("Welcome to Our photos", photos);
		assertTrue(photos.contains("/login-page/family/background/light"), photos);
		assertHeading("Welcome to shop", clientPage("shop-client", "https://shop.example.com/cb"));
		assertHeading("Welcome to Our photos", clientPage("shop-client", "https://elsewhere.example.org/cb"));
		assertHeading("Welcome to other-client", clientPage("other-client", "https://off.example.com/cb"));

		Files.writeString(tempDir.resolve("servers.json"), "{ not json");
		assertHeading("Welcome to Selfie Proxy", clientPage("shop-client", "https://shop.example.com/cb"));
	}

	@Test
	void anExceptionHasItsOwnLoginPageAndName() throws Exception {
		String family = page(authorize("partly.example.com", "/family/*"));
		assertHeading("Welcome to Family part", family);
		assertTrue(family.contains("/login-page/family/background/light"), family);
		assertHeading("Welcome to partly", page(authorize("partly.example.com", "/first/*")));
		assertHeading("Welcome to partly", page(authorize("partly.example.com", "/api/*")));
		assertHeading("Welcome to partly", page(authorize("partly.example.com")));
		assertHeading("Welcome to Part", page(authorize("mixed.example.com", "/part/*")));
		assertHeading("Welcome to Whole", page(authorize("mixed.example.com", "/made-up")));
		assertHeading("Welcome to Whole", page(authorize("mixed.example.com")));
	}

	@Test
	void theFirstSupportedLanguageOfTheBrowserIsUsed() throws Exception {
		String login = authorize("archive.example.com");
		for (String dutch : new String[] {"nl", "nl-BE,en;q=0.9", "NL-nl", "en;q=0.5,nl;q=0.8", "is,nl;q=0.9,en;q=0.8",
				"is-IS,is;q=0.9,sq;q=0.8,nl-NL;q=0.7", "nl-SR,pt-BR;q=0.9", "en;q=0,nl;q=0.1"}) {
			assertHeading("Welkom bij Family archive", page(login, dutch));
		}
		for (String english : new String[] {null, "en-US,nl;q=0.9", "is,en-GB;q=0.9,nl;q=0.8", "is,sq;q=0.9", "*", "", "nl;q=0",
				"nonsense;q=x", ";;,"}) {
			assertHeading("Welcome to Family archive", page(login, english));
		}
		assertHeading("Croeso i Family archive", page(login, "cy-GB,nl;q=0.9"));
		assertTrue(page(login, "he").contains("lang=\"he\" dir=\"rtl\""));
		assertTrue(page(login, "ar-EG").contains("lang=\"ar-EG\" dir=\"rtl\""), page(login, "ar-EG"));
	}

	@Test
	void allTextsAreInTheLanguageAndAMissingOneIsEnglish() throws Exception {
		String page = page(authorize("plain.example.com"), "nl");
		assertTrue(page.contains("lang=\"nl\" dir=\"ltr\""), page);
		assertTrue(page.contains(">Gebruikersnaam of e-mailadres</label>"), page);
		assertTrue(page.contains(">Wachtwoord</label>"), page);
		assertTrue(page.contains("<span>Aangemeld blijven</span>"), page);
		assertTrue(page.contains(">Inloggen</button>"), page);
		assertTrue(page.contains("<span>Beschermd door</span> <a href=\"https://www.selfieproxy.net\">Selfie Proxy</a>"
				+ " - <a href=\"https://github.com/jeltechnologies/selfieproxy\">GitHub</a></footer>"), page);
		assertFalse(page.contains("MIT"), page);
	}

	@Test
	void aMissingTextOfAnAddedLanguageIsEnglish() throws Exception {
		String page = page(authorize("plain.example.com"), "cy");
		assertTrue(page.contains(">Password</label>"), page);
		assertTrue(page.contains("<span>Diogelir &lt;gan&gt;</span>"), page);
	}

	@Test
	void someLanguagesHaveSeveralWordings() {
		assertEquals("Velkommen til", loginLanguages.choose("nb-NO").text().welcome());
		assertEquals("Velkomen til", loginLanguages.choose("nn-NO,nn;q=0.9,nb;q=0.8").text().welcome());
		assertEquals("Senha", loginLanguages.choose("pt").text().passwordLabel());
		assertEquals("Palavra-passe", loginLanguages.choose("pt-PT").text().passwordLabel());
		assertEquals("登录", loginLanguages.choose("zh-CN").text().loginButtonLabel());
		assertEquals("登录", loginLanguages.choose("zh-Hans-CN").text().loginButtonLabel());
		assertEquals("登入", loginLanguages.choose("zh-HK").text().loginButtonLabel());
		assertEquals("登入", loginLanguages.choose("zh-Hant-TW").text().loginButtonLabel());
	}

	@Test
	void theLanguagesInTheJarAreComplete() throws Exception {
		Set<String> locales = new HashSet<>();
		for (LoginLanguages.BuiltIn language : loginLanguages.builtIn()) {
			assertFalse(language.name().isBlank());
			for (RecordComponent text : LoginText.class.getRecordComponents()) {
				String value = (String) text.getAccessor().invoke(language.text());
				assertTrue(value != null && !value.isBlank(), language.name() + " " + text.getName());
			}
			for (String locale : language.locales()) {
				assertTrue(locales.add(locale), locale);
				assertEquals(locale, loginLanguages.choose(locale).code());
			}
		}
		assertEquals(118, locales.size());
	}

	@Test
	void unreadableFilesNeverBlockTheLogin() throws Exception {
		Files.writeString(tempDir.resolve("login-pages.json"), "[{\"id");
		assertDefault("Family archive", "archive.example.com");
		Files.delete(tempDir.resolve("login-pages.json"));
		assertDefault("Family archive", "archive.example.com");
		Files.writeString(tempDir.resolve("servers.json"), "{\"archive");
		assertDefault("Selfie Proxy", "archive.example.com");
		Files.delete(tempDir.resolve("servers.json"));
		assertDefault("Selfie Proxy", "archive.example.com");
		Files.writeString(tempDir.resolve("login-languages.json"), "{\"cy");
		assertHeading("Welkom bij Selfie Proxy", page(authorize(null), "cy,nl;q=0.9"));
		Files.delete(tempDir.resolve("login-languages.json"));
		assertHeading("Welcome to Selfie Proxy", page(authorize(null), "cy"));
	}

	@Test
	void onlyImagesOfALoginPageAreServed() throws Exception {
		assertEquals("image", page("/login-page/family/background/light"));
		for (String none : new String[] {"family/background/dark", "family/background/other", "html/background/light", "gone/background/light"}) {
			assertEquals(404, mockMvc.perform(get("/login-page/" + none)).andReturn().getResponse().getStatus(), none);
		}
	}

	private String login(String authzId, String username, String password) throws Exception {
		return mockMvc.perform(post("/login").param("username", username).param("password", password)
				.param("authz_id", authzId).header("Accept-Language", "nl")).andReturn().getResponse().getContentAsString();
	}

	@Test
	void errorsAreInTheLanguageAndTheLoginPageStays() throws Exception {
		userStore.add(new User("disabled-user", passwordEncoder.encode("right")).withDisabled(true));
		String loginForm = authorize("archive.example.com");
		String authzId = loginForm.substring(loginForm.indexOf('=') + 1);

		String wrong = login(authzId, "nobody", "wrong");
		assertTrue(wrong.contains(">Onjuiste gebruikersnaam of onjuist wachtwoord.</p>"), wrong);
		assertHeading("Welkom bij Family archive", wrong);
		String disabled = login(authzId, "disabled-user", "right");
		assertTrue(disabled.contains(">Dit account is uitgeschakeld.</p>"), disabled);
		String last = "";
		for (int i = 0; i < 20 && !last.contains("Te veel"); i++) {
			last = login(authzId, "nobody", "wrong");
		}
		assertTrue(last.contains(">Te veel mislukte pogingen. Probeer het later opnieuw.</p>"), last);
	}

	@Test
	void theChangePasswordPageIsInEnglish() throws Exception {
		String loginForm = authorize("plain.example.com");
		String authzId = loginForm.substring(loginForm.indexOf('=') + 1);
		String page = page("/change-password?authz_id=" + authzId, "nl");
		assertHeading("plain", page);
		assertTrue(page.contains("<span>Protected by</span>"), page);
		String refused = mockMvc.perform(post("/change-password").param("username", "admin").param("newPassword", "a")
				.param("confirmNewPassword", "b").param("authz_id", authzId)).andReturn().getResponse().getContentAsString();
		assertHeading("plain", refused);
	}

	@Test
	void theLoggedOutPageIsInTheLanguage() throws Exception {
		String page = page("/logged-out?return_to=https://archive.example.com/", "is,nl;q=0.5");
		assertHeading("Family archive", page);
		assertTrue(page.contains("<p>Je bent uitgelogd.</p>"), page);
		assertTrue(page.contains(">Opnieuw inloggen</a>"), page);
		assertHeading("Selfie Proxy", page("/logged-out?return_to=/"));
		String unknown = page("/logged-out?return_to=https://evil.example/");
		assertHeading("Selfie Proxy", unknown);
		assertTrue(unknown.contains("<p>You have been logged out.</p>"), unknown);
		assertFalse(unknown.contains("evil"), unknown);
	}
}
