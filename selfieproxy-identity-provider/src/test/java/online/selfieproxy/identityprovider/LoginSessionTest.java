package online.selfieproxy.identityprovider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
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

import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserStore;

/**
 * When an existing login may be reused silently for another domain, and when the login form has to
 * come back: a server with a stricter session limit (max_age), a removed user, a changed password.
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
		registry.add("internal-api.token-path", () -> tempDir.resolve("token").toString());
		registry.add("internal-api.port", () -> "0");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private UserStore userStore;

	@Autowired
	private PasswordEncoder passwordEncoder;

	private Cookie session;

	@BeforeEach
	void logIn() throws Exception {
		userStore.remove("alice");
		userStore.add(new User("alice", passwordEncoder.encode(PASSWORD)));

		String loginForm = authorize(null, null);
		assertTrue(loginForm.startsWith("/login?authz_id="), loginForm);
		var response = mockMvc.perform(post("/login")
				.param("username", "alice")
				.param("password", PASSWORD)
				.param("authz_id", loginForm.substring(loginForm.indexOf('=') + 1))).andReturn().getResponse();
		String header = response.getHeader("Set-Cookie");
		session = new Cookie("selfieproxy_idp_session", header.substring(header.indexOf('=') + 1, header.indexOf(';')));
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
		String location = authorize(session, "300");
		String code = location.substring(location.indexOf("code=") + 5, location.indexOf("&state="));

		String body = mockMvc.perform(post("/token")
				.contentType("application/x-www-form-urlencoded")
				.param("grant_type", "authorization_code")
				.param("code", code)
				.param("redirect_uri", REDIRECT_URI)
				.param("code_verifier", VERIFIER)).andReturn().getResponse().getContentAsString();

		String idToken = body.replaceAll(".*\"id_token\":\"([^\"]+)\".*", "$1");
		var claims = SignedJWT.parse(idToken).getJWTClaimsSet();
		assertEquals("alice", claims.getSubject());
		long authTime = claims.getLongClaim("auth_time");
		assertTrue(authTime <= before + 1 && authTime > before - 60, "auth_time " + authTime);
	}
}
