package online.selfieproxy.identityprovider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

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

import com.nimbusds.jwt.SignedJWT;

import jakarta.servlet.http.Cookie;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.AdminUser;
import online.selfieproxy.identityprovider.domain.AdminUserStore;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserStore;

/**
 * When an existing login may be reused silently for another domain, and when the login form has to
 * come back: a client's max_age, a removed user, a changed password.
 * The same events must also end the refresh tokens boringproxy checks its running sessions with.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LoginSessionTest {

	private static final String REDIRECT_URI = "https://proxylistener.example.com/oidc/callback";
	private static final String VERIFIER = "a-verifier-that-is-long-enough-for-the-pkce-specification";
	private static final String PASSWORD = "correct horse battery staple";

	@TempDir
	private static Path tempDir;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("admin-portal.user-store-path", () -> tempDir.resolve("admin-user.json").toString());
		registry.add("users.store-path", () -> tempDir.resolve("users.json").toString());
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
	private SsoProperties ssoProperties;

	@Autowired
	private AdminUserStore adminUserStore;

	@Autowired
	private IdpSessionService idpSessionService;

	private Cookie session;

	@BeforeEach
	void logIn() throws Exception {
		userStore.remove("alice");
		userStore.add(new User("alice", passwordEncoder.encode(PASSWORD)));

		session = cookieValue(submitLogin(authorize(null, null), null, false));
	}

	/** Returns the Set-Cookie header. */
	private String submitLogin(String loginForm, Cookie cookie, boolean rememberMe) throws Exception {
		assertLoginForm(loginForm);
		var request = post("/login")
				.param("username", "alice")
				.param("password", PASSWORD)
				.param("authz_id", loginForm.substring(loginForm.indexOf('=') + 1));
		if (rememberMe) {
			request.param("remember_me", "true");
		}
		if (cookie != null) {
			request.cookie(cookie);
		}
		return mockMvc.perform(request).andReturn().getResponse().getHeader("Set-Cookie");
	}

	private static Cookie cookieValue(String header) {
		return new Cookie("selfieproxy_idp_session", header.substring(header.indexOf('=') + 1, header.indexOf(';')));
	}

	private String exchange(Cookie cookie) throws Exception {
		String location = authorize(cookie, null);
		return mockMvc.perform(post("/token")
				.contentType("application/x-www-form-urlencoded")
				.param("grant_type", "authorization_code")
				.param("code", location.substring(location.indexOf("code=") + 5, location.indexOf("&state=")))
				.param("redirect_uri", REDIRECT_URI)
				.param("code_verifier", VERIFIER)).andReturn().getResponse().getContentAsString();
	}

	private static String field(String json, String name) {
		return json.replaceAll(".*\"" + name + "\":\"([^\"]+)\".*", "$1");
	}

	private String refresh(String refreshToken) throws Exception {
		return mockMvc.perform(post("/token")
				.contentType("application/x-www-form-urlencoded")
				.param("grant_type", "refresh_token")
				.param("refresh_token", refreshToken)).andReturn().getResponse().getContentAsString();
	}

	private void assertStands(String refreshToken) throws Exception {
		String body = refresh(refreshToken);
		assertEquals("alice", SignedJWT.parse(field(body, "id_token")).getJWTClaimsSet().getSubject());
	}

	private void assertEnded(String refreshToken) throws Exception {
		assertEquals("invalid_grant", field(refresh(refreshToken), "error"));
	}

	private String authorize(Cookie cookie, String maxAge) throws Exception {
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
		if (maxAge != null) {
			request.param("max_age", maxAge);
		}
		return mockMvc.perform(request).andReturn().getResponse().getRedirectedUrl();
	}

	private void assertSilent(String location) {
		assertTrue(location.startsWith(REDIRECT_URI + "?code="), location);
	}

	private void assertLoginForm(String location) {
		assertTrue(location.startsWith("/login?"), location);
	}

	@Test
	void anExistingLoginIsReused() throws Exception {
		assertSilent(authorize(session, null));
		assertSilent(authorize(session, "300"));
	}

	@Test
	void aLoginOlderThanMaxAgeIsNotReusedButStillWorksElsewhere() throws Exception {
		assertLoginForm(authorize(session, "0"));
		assertSilent(authorize(session, null));
	}

	@Test
	void aRemovedUserIsNotLoggedInSilently() throws Exception {
		userStore.remove("alice");
		assertLoginForm(authorize(session, null));
	}

	@Test
	void aRenamedUserIsNotLoggedInSilently() throws Exception {
		userStore.rename("alice", "alice2");
		assertLoginForm(authorize(session, null));
		userStore.remove("alice2");
	}

	@Test
	void aChangedPasswordEndsTheLogin() throws Exception {
		userStore.updatePassword("alice", passwordEncoder.encode("another password entirely"));
		assertLoginForm(authorize(session, null));
	}

	@Test
	void theIdTokenSaysWhenThePasswordWasEntered() throws Exception {
		long before = Instant.now().getEpochSecond();
		var claims = SignedJWT.parse(field(exchange(session), "id_token")).getJWTClaimsSet();
		assertEquals("alice", claims.getSubject());
		long authTime = claims.getLongClaim("auth_time");
		assertTrue(authTime <= before + 1 && authTime > before - 60, "auth_time " + authTime);
	}

	@Test
	void aDisabledUserIsLoggedOutAndCannotLogInUntilEnabled() throws Exception {
		String token = field(exchange(session), "refresh_token");
		userStore.setDisabled("alice", true);

		assertEnded(token);
		assertLoginForm(authorize(session, null));
		String loginForm = authorize(null, null);
		var refused = mockMvc.perform(post("/login")
				.param("username", "alice")
				.param("password", PASSWORD)
				.param("authz_id", loginForm.substring(loginForm.indexOf('=') + 1))).andReturn().getResponse();
		assertTrue(refused.getContentAsString().contains("This account is disabled."));
		assertEquals(null, refused.getHeader("Set-Cookie"));

		userStore.setDisabled("alice", false);
		assertSilent(authorize(cookieValue(submitLogin(authorize(null, null), null, false)), null));
	}

	@Test
	void theLastLoginIsRecorded() throws Exception {
		Instant lastLogin = userStore.find("alice").orElseThrow().lastLoginAt();
		assertTrue(lastLogin != null && lastLogin.isAfter(Instant.now().minusSeconds(60)), "lastLoginAt " + lastLogin);
		assertSilent(authorize(session, null));
		assertEquals(lastLogin, userStore.find("alice").orElseThrow().lastLoginAt(), "a silent login is not a login");
	}

	@Test
	void anActiveLoginShowsWhenItEnds() throws Exception {
		var ordinary = idpSessionService.activeLogins().get("alice");
		long minutes = Duration.between(Instant.now(), ordinary.endsAt()).toMinutes();
		assertTrue(minutes >= 29 && minutes <= 30 && !ordinary.rememberMe(), ordinary.toString());

		submitLogin(authorize(null, null), null, true);
		var remembered = idpSessionService.activeLogins().get("alice");
		assertTrue(Duration.between(Instant.now(), remembered.endsAt()).toDays() >= 29 && remembered.rememberMe(), remembered.toString());

		userStore.setDisabled("alice", true);
		assertEquals(null, idpSessionService.activeLogins().get("alice"));
	}

	@Test
	void aRefreshTokenWorksRepeatedlyAndUnknownOnesDoNot() throws Exception {
		String token = field(exchange(session), "refresh_token");
		assertStands(token);
		assertStands(token);
		assertEnded("made-up");
	}

	@Test
	void removingTheUserEndsRefreshTokens() throws Exception {
		String token = field(exchange(session), "refresh_token");
		userStore.remove("alice");
		assertEnded(token);
		userStore.add(new User("alice", passwordEncoder.encode(PASSWORD)));
		assertEnded(token);
	}

	@Test
	void aChangedPasswordEndsRefreshTokens() throws Exception {
		String token = field(exchange(session), "refresh_token");
		userStore.updatePassword("alice", passwordEncoder.encode("another password entirely"));
		assertEnded(token);
	}

	@Test
	void loggingOutEndsEveryServerOfThisBrowserOnly() throws Exception {
		String first = field(exchange(session), "refresh_token");
		Cookie again = cookieValue(submitLogin(authorize(session, "0"), session, false));
		String second = field(exchange(again), "refresh_token");
		Cookie otherBrowser = cookieValue(submitLogin(authorize(null, null), null, false));
		String other = field(exchange(otherBrowser), "refresh_token");

		mockMvc.perform(get("/logged-out").cookie(again));

		assertEnded(first);
		assertEnded(second);
		assertStands(other);
	}

	@Test
	void rememberMeLastsLonger() throws Exception {
		assertTrue(mockMvc.perform(get(authorize(null, null))).andReturn().getResponse().getContentAsString().contains("Remember me"));

		String ordinary = submitLogin(authorize(null, null), null, false);
		assertTrue(ordinary.contains("Max-Age=36000;"), ordinary);

		String remembered = submitLogin(authorize(null, null), null, true);
		assertTrue(remembered.contains("Max-Age=2592000;"), remembered);
	}

	@Test
	void rememberMeIsIgnoredForTheAdmin() throws Exception {
		AdminUser original = adminUserStore.load();
		adminUserStore.save(new AdminUser("admin", passwordEncoder.encode(PASSWORD), false));
		try {
			String loginForm = authorize(null, null);
			String header = mockMvc.perform(post("/login")
					.param("username", "admin")
					.param("password", PASSWORD)
					.param("authz_id", loginForm.substring(loginForm.indexOf('=') + 1))
					.param("remember_me", "true")).andReturn().getResponse().getHeader("Set-Cookie");
			assertTrue(header.contains("Max-Age=36000;"), header);
		} finally {
			adminUserStore.save(original);
		}
	}

	@Test
	void loginsSurviveARestartAndNoTokenIsStoredReadably() throws Exception {
		String token = field(exchange(session), "refresh_token");
		assertTrue(new IdpSessionService(ssoProperties, adminUserStore, userStore).refresh(token).isPresent());

		String stored = Files.readString(tempDir.resolve("login-sessions.json"));
		assertFalse(stored.contains(token));
		assertFalse(stored.contains(session.getValue()));
	}
}
