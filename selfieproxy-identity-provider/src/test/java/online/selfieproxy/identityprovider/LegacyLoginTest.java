package online.selfieproxy.identityprovider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import jakarta.servlet.http.Cookie;

import online.selfieproxy.identityprovider.domain.LegacyHashes;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserStore;
import online.selfieproxy.identityprovider.internalapi.InternalUsersController;
import online.selfieproxy.identityprovider.internalapi.dto.UserExportDto;

/** Logging in with a password hash imported from Keycloak, and its replacement with bcrypt. */
@SpringBootTest
@AutoConfigureMockMvc
class LegacyLoginTest {

	private static final String REDIRECT_URI = "https://proxylistener.example.com/oidc/callback";
	private static final String VERIFIER = "a-verifier-that-is-long-enough-for-the-pkce-specification";
	private static final String PASSWORD = "the password from keycloak";
	private static final String LEGACY_HASH = LegacyHashes.argon2id(PASSWORD);

	@TempDir
	private static Path tempDir;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("admin-portal.bootstrap-password", () -> "bootstrap-password");
		registry.add("admin-portal.user-store-path", () -> tempDir.resolve("admin-user.json").toString());
		registry.add("users.store-path", () -> tempDir.resolve("users.json").toString());
		registry.add("programs.store-path", () -> tempDir.resolve("connected-programs.json").toString());
		registry.add("sso.client-redirect-uri", () -> REDIRECT_URI);
		registry.add("sso.signing-key-path", () -> tempDir.resolve("key.pem").toString());
		registry.add("sso.session-store-path", () -> tempDir.resolve("login-sessions.json").toString());
		registry.add("internal-api.token-path", () -> tempDir.resolve("token").toString());
		registry.add("internal-api.port", () -> "0");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private UserStore userStore;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private InternalUsersController internalUsersController;

	@BeforeEach
	void importArjen() {
		userStore.remove("arjen");
		userStore.remove("carla");
		userStore.add(new User("arjen", null, false, null, LEGACY_HASH));
	}

	private String authorize(Cookie cookie) throws Exception {
		String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
				MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.UTF_8)));
		var request = get("/authorize")
				.param("response_type", "code")
				.param("client_id", "selfieproxy")
				.param("redirect_uri", REDIRECT_URI)
				.param("state", "some-state")
				.param("code_challenge", challenge)
				.param("code_challenge_method", "S256");
		if (cookie != null) {
			request.cookie(cookie);
		}
		return mockMvc.perform(request).andReturn().getResponse().getRedirectedUrl();
	}

	private MockHttpServletResponse login(String password) throws Exception {
		return login("arjen", password);
	}

	private MockHttpServletResponse login(String username, String password) throws Exception {
		String loginForm = authorize(null);
		return mockMvc.perform(post("/login")
				.param("username", username)
				.param("password", password)
				.param("authz_id", loginForm.substring(loginForm.indexOf('=') + 1))).andReturn().getResponse();
	}

	@Test
	void theKeycloakPasswordWorksOnceAndIsThenStoredAsBcrypt() throws Exception {
		MockHttpServletResponse response = login(PASSWORD);
		assertTrue(response.getRedirectedUrl().startsWith("/authorize?authz_id="), response.getRedirectedUrl());

		User arjen = userStore.find("arjen").orElseThrow();
		assertNull(arjen.legacyPasswordHash());
		assertTrue(passwordEncoder.matches(PASSWORD, arjen.passwordHash()));
		String stored = Files.readString(tempDir.resolve("users.json"));
		assertFalse(stored.contains("legacyPasswordHash"));
		assertFalse(stored.contains("argon2id"));

		String header = response.getHeader("Set-Cookie");
		Cookie session = new Cookie("selfieproxy_idp_session", header.substring(header.indexOf('=') + 1, header.indexOf(';')));
		assertTrue(authorize(session).startsWith(REDIRECT_URI + "?code="), "the new login is valid against the store");

		assertTrue(login(PASSWORD).getRedirectedUrl().startsWith("/authorize?authz_id="), "and bcrypt works from now on");
	}

	@Test
	void aWrongPasswordFailsAndChangesNothing() throws Exception {
		String before = Files.readString(tempDir.resolve("users.json"));
		MockHttpServletResponse response = login("not the password");
		assertTrue(response.getContentAsString().contains("Invalid user name or password."));
		assertNull(response.getHeader("Set-Cookie"));
		assertEquals(before, Files.readString(tempDir.resolve("users.json")));
	}

	@Test
	void aDisabledLegacyUserCannotLogIn() throws Exception {
		userStore.setDisabled("arjen", true);
		MockHttpServletResponse response = login(PASSWORD);
		assertTrue(response.getContentAsString().contains("This account is disabled."));
		assertNull(response.getHeader("Set-Cookie"));
		assertTrue(userStore.find("arjen").orElseThrow().hasLegacyPassword());
	}

	@Test
	void failedLegacyAttemptsAreRateLimited() throws Exception {
		userStore.add(new User("carla", null, false, null, LEGACY_HASH));
		for (int i = 0; i < 7; i++) {
			login("carla", "wrong " + i);
		}
		MockHttpServletResponse response = login("carla", PASSWORD);
		assertTrue(response.getContentAsString().contains("Too many failed attempts."), response.getContentAsString());
		assertTrue(userStore.find("carla").orElseThrow().hasLegacyPassword());
	}

	@Test
	void aConfigurationExportCarriesTheKeycloakHashSoARestoredUserCanStillLogIn() throws Exception {
		UserExportDto exported = internalUsersController.export().stream()
				.filter(u -> u.username().equals("arjen")).findFirst().orElseThrow();
		assertNull(exported.passwordHash());
		assertEquals(LEGACY_HASH, exported.legacyPasswordHash());

		userStore.remove("arjen");
		assertTrue(internalUsersController.importUser(exported).success());
		assertEquals(LEGACY_HASH, userStore.find("arjen").orElseThrow().legacyPasswordHash());
		assertTrue(login(PASSWORD).getRedirectedUrl().startsWith("/authorize?authz_id="));
		assertFalse(userStore.find("arjen").orElseThrow().hasLegacyPassword());
	}

	@Test
	void importingOverAnExistingUserReplacesTheirPasswordEitherWay() {
		String bcrypt = passwordEncoder.encode("a bcrypt password");
		assertTrue(internalUsersController.importUser(new UserExportDto("arjen", bcrypt, false)).success());
		User arjen = userStore.find("arjen").orElseThrow();
		assertEquals(bcrypt, arjen.passwordHash());
		assertNull(arjen.legacyPasswordHash());

		assertTrue(internalUsersController.importUser(new UserExportDto("arjen", null, false, LEGACY_HASH)).success());
		arjen = userStore.find("arjen").orElseThrow();
		assertNull(arjen.passwordHash());
		assertEquals(LEGACY_HASH, arjen.legacyPasswordHash());
	}

	@Test
	void anExportWithNoUsablePasswordIsRejectedAndBcryptWins() {
		assertFalse(internalUsersController.importUser(new UserExportDto("dirk", null, false)).success());
		assertFalse(internalUsersController.importUser(new UserExportDto("dirk", null, false, "argon2id$broken")).success());
		assertTrue(userStore.find("dirk").isEmpty());

		assertTrue(internalUsersController.importUser(
				new UserExportDto("dirk", passwordEncoder.encode("x"), false, LEGACY_HASH)).success());
		assertFalse(userStore.find("dirk").orElseThrow().hasLegacyPassword(), "a bcrypt hash wins");
		userStore.remove("dirk");
	}
}
