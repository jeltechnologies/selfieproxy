package online.selfieproxy.identityprovider;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Which name the login pages show, and that a problem with servers.json never blocks a login. */
@SpringBootTest
@AutoConfigureMockMvc
class LoginPageNameTest {

	private static final String REDIRECT_URI = "https://proxylistener.example.com/oidc/callback";

	@TempDir
	private static Path tempDir;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("admin-portal.bootstrap-password", () -> "bootstrap-password");
		registry.add("admin-portal.user-store-path", () -> tempDir.resolve("admin-user.json").toString());
		registry.add("users.store-path", () -> tempDir.resolve("users.json").toString());
		registry.add("users.groups-store-path", () -> tempDir.resolve("user-groups.json").toString());
		registry.add("sso.client-redirect-uri", () -> REDIRECT_URI);
		registry.add("sso.primary-domain", () -> "example.com");
		registry.add("sso.signing-key-path", () -> tempDir.resolve("key.pem").toString());
		registry.add("sso.session-store-path", () -> tempDir.resolve("login-sessions.json").toString());
		registry.add("internal-api.token-path", () -> tempDir.resolve("token").toString());
		registry.add("internal-api.port", () -> "0");
		registry.add("selfieproxy.login-screen-settings-path", () -> tempDir.resolve("login-screen.json").toString());
		registry.add("selfieproxy.servers-path", () -> tempDir.resolve("servers.json").toString());
	}

	@Autowired
	private MockMvc mockMvc;

	@BeforeEach
	void servers() throws Exception {
		Files.writeString(tempDir.resolve("servers.json"), """
				{
				  "archive.example.com": {"subdomain": "archive", "web": {"port": 80, "authMethod": "SSO", "loginPageName": "Family archive"}},
				  "plain.example.com": {"web": {"authMethod": "SSO"}},
				  "html.example.com": {"web": {"authMethod": "SSO", "loginPageName": "<b>Bold</b>"}},
				  "open.example.com": {"web": {"authMethod": "NONE", "loginPageName": "Open"}},
				  "ssh.example.com": {"web": null}
				}
				""");
	}

	private String authorize(String domain) throws Exception {
		var request = get("/authorize")
				.param("response_type", "code")
				.param("client_id", "selfieproxy")
				.param("redirect_uri", REDIRECT_URI)
				.param("code_challenge", "challenge")
				.param("code_challenge_method", "S256");
		if (domain != null) {
			request.param("login_domain", domain);
		}
		return mockMvc.perform(request).andReturn().getResponse().getRedirectedUrl();
	}

	private String page(String url) throws Exception {
		return mockMvc.perform(get(url)).andReturn().getResponse().getContentAsString();
	}

	private void assertWelcome(String name, String domain) throws Exception {
		String page = page(authorize(domain));
		assertTrue(page.contains("<title>Welcome to " + name + "</title>"), page);
		assertTrue(page.contains("<span>Welcome to " + name + "</span>"), page);
	}

	@Test
	void theLoginPageNamesTheServer() throws Exception {
		assertWelcome("Family archive", "archive.example.com");
		assertWelcome("Family archive", "Archive.Example.com");
		assertWelcome("plain.example.com", "plain.example.com");
		assertWelcome("&lt;b&gt;Bold&lt;/b&gt;", "html.example.com");
	}

	@Test
	void anythingElseIsSelfieProxy() throws Exception {
		assertWelcome("Selfie Proxy", null);
		assertWelcome("Selfie Proxy", "selfieproxy.example.com");
		assertWelcome("Selfie Proxy", "open.example.com");
		assertWelcome("Selfie Proxy", "ssh.example.com");
	}

	@Test
	void anUnreadableServersFileOnlyCostsTheName() throws Exception {
		Files.writeString(tempDir.resolve("servers.json"), "{\"archive");
		assertWelcome("Selfie Proxy", "archive.example.com");
		Files.delete(tempDir.resolve("servers.json"));
		assertWelcome("Selfie Proxy", "archive.example.com");
	}

	@Test
	void theNameStaysAfterAWrongPasswordAndOnTheChangePasswordPage() throws Exception {
		String loginForm = authorize("archive.example.com");
		String authzId = loginForm.substring(loginForm.indexOf('=') + 1);

		String again = mockMvc.perform(post("/login").param("username", "nobody").param("password", "wrong")
				.param("authz_id", authzId)).andReturn().getResponse().getContentAsString();
		assertTrue(again.contains("Invalid user name or password."), again);
		assertTrue(again.contains("<span>Welcome to Family archive</span>"), again);

		assertTrue(page("/change-password?authz_id=" + authzId).contains("<span>Welcome to Family archive</span>"));
		String refused = mockMvc.perform(post("/change-password").param("username", "admin").param("newPassword", "a")
				.param("confirmNewPassword", "b").param("authz_id", authzId)).andReturn().getResponse().getContentAsString();
		assertTrue(refused.contains("<span>Welcome to Family archive</span>"), refused);
	}

	@Test
	void aBlankSloganIsNotShown() throws Exception {
		assertTrue(page(authorize(null)).contains("class=\"slogan"));
		Path settings = tempDir.resolve("login-screen.json");
		try {
			Files.writeString(settings, "{\"slogan\": \"\"}");
			String page = page(authorize(null));
			assertFalse(page.contains("class=\"slogan"), page);
			Files.writeString(settings, "{\"slogan\": null}");
			assertTrue(page(authorize(null)).contains("class=\"slogan"));
		} finally {
			Files.deleteIfExists(settings);
		}
	}

	@Test
	void theLoggedOutPageHasTheNameOnly() throws Exception {
		String page = page("/logged-out?return_to=https://archive.example.com/");
		assertTrue(page.contains("<span>Family archive</span></h1>"), page);
		assertTrue(page("/logged-out?return_to=/").contains("<span>Selfie Proxy</span></h1>"));
		String unknown = page("/logged-out?return_to=https://evil.example/");
		assertTrue(unknown.contains("<span>Selfie Proxy</span></h1>"), unknown);
		assertFalse(unknown.contains("evil"), unknown);
	}
}
