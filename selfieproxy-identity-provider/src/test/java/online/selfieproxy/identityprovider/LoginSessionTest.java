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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import jakarta.servlet.http.Cookie;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.AdminUser;
import online.selfieproxy.identityprovider.domain.AdminUserStore;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserProfiles;
import online.selfieproxy.identityprovider.domain.UserStore;
import online.selfieproxy.identityprovider.internalapi.InternalUserGroupsController;
import online.selfieproxy.identityprovider.internalapi.InternalUsersController;
import online.selfieproxy.identityprovider.internalapi.dto.CreateUserRequestDto;
import online.selfieproxy.identityprovider.internalapi.dto.UpdateUserRequestDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserExportDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserGroupDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserGroupResultDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserResultDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserSummaryDto;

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
		registry.add("admin-portal.bootstrap-password", () -> "bootstrap-password");
		registry.add("admin-portal.user-store-path", () -> tempDir.resolve("admin-user.json").toString());
		registry.add("users.store-path", () -> tempDir.resolve("users.json").toString());
		registry.add("programs.store-path", () -> tempDir.resolve("connected-programs.json").toString());
		registry.add("users.groups-store-path", () -> tempDir.resolve("user-groups.json").toString());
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

	@Autowired
	private InternalUsersController internalUsersController;

	@Autowired
	private InternalUserGroupsController groupsController;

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

	private JWTClaimsSet idToken() throws Exception {
		return SignedJWT.parse(field(exchange(session), "id_token")).getJWTClaimsSet();
	}

	@Test
	void theIdTokenCarriesTheProfileAndAttributes() throws Exception {
		Map<String, Object> attributes = new LinkedHashMap<>();
		attributes.put("familie_archief_person_nr", "123");
		attributes.put("locale", "nl");
		attributes.put("code", "007");
		attributes.put("is_admin", "true");
		attributes.put("IS_ADMIN", "true");
		attributes.put("Sub", "admin");
		attributes.put("nonce", "5");
		userStore.update("alice", u -> u.withProfile("Alice", "Jansen", "alice@example.com", UserProfiles.attributes(attributes)));

		JWTClaimsSet claims = idToken();
		assertEquals(123L, claims.getClaim("familie_archief_person_nr"));
		assertEquals("nl", claims.getClaim("locale"));
		assertEquals("007", claims.getClaim("code"));
		assertEquals("alice@example.com", claims.getClaim("email"));
		assertEquals("Alice Jansen", claims.getClaim("name"));
		assertEquals("Alice", claims.getClaim("given_name"));
		assertEquals("Jansen", claims.getClaim("family_name"));
		assertEquals("alice", claims.getClaim("preferred_username"));
		assertEquals("alice", claims.getSubject());
		assertEquals(false, claims.getClaim("is_admin"));
		for (String reserved : List.of("IS_ADMIN", "Sub", "nonce")) {
			assertFalse(claims.getClaims().containsKey(reserved), reserved);
		}

		userStore.update("alice", u -> u.withProfile(null, null, null, null));
		claims = idToken();
		assertEquals("alice", claims.getClaim("name"));
		for (String absent : List.of("email", "given_name", "family_name", "locale", "familie_archief_person_nr")) {
			assertFalse(claims.getClaims().containsKey(absent), absent);
		}
	}

	private String tryLogin(String username, String password) throws Exception {
		String loginForm = authorize(null, null);
		var response = mockMvc.perform(post("/login").param("username", username).param("password", password)
				.param("authz_id", loginForm.substring(loginForm.indexOf('=') + 1))).andReturn().getResponse();
		return response.getRedirectedUrl() != null ? "ok" : response.getContentAsString();
	}

	@Test
	void usernameAndEmailBothWorkAndShareOneLimitOnFailedAttempts() throws Exception {
		userStore.add(new User("eva", passwordEncoder.encode(PASSWORD)).withProfile(null, null, "eva@example.com", null));
		try {
			assertEquals("ok", tryLogin("eva", PASSWORD));
			assertEquals("ok", tryLogin("EVA@example.com", PASSWORD));
			for (int i = 0; i < 8; i++) {
				tryLogin(i % 2 == 0 ? "eva" : i % 4 == 1 ? "eva@example.com" : "Eva@example.com", "wrong");
			}
			assertTrue(tryLogin("eva", PASSWORD).contains("Too many failed attempts."));
			assertTrue(tryLogin("eva@example.com", PASSWORD).contains("Too many failed attempts."));
		} finally {
			userStore.remove("eva");
		}
	}

	private UserResultDto create(String username, String email, Map<String, Object> attributes) {
		return internalUsersController.create(new CreateUserRequestDto(username, "Correcthorse12", "Correcthorse12", " Fred ", "", email, attributes));
	}

	private UserResultDto update(String username, String newUsername, String email, Map<String, Object> attributes) {
		return (UserResultDto) internalUsersController.update(username, new UpdateUserRequestDto(newUsername, "", "", "", null,
				"Fred", "", email, attributes)).getBody();
	}

	@Test
	void aUserNeedsAUsernameOrAnEmail() {
		assertEquals(List.of("Enter an email address or a user name."), create(" ", "", null).errors());
		assertEquals(List.of("That is not a valid email address."), create("fred", "fred", null).errors());

		assertTrue(create("", "fred@example.com", Map.of("nr", "5", "x", "y")).success());
		User fred = userStore.find("fred@example.com").orElseThrow();
		assertEquals("fred@example.com", fred.email());
		assertEquals("Fred", fred.firstName());
		assertEquals(null, fred.lastName());
		assertEquals(Map.of("nr", 5, "x", "y"), fred.attributes());

		assertTrue(update("fred@example.com", "fred", "fred@example.com", null).success());
		assertEquals(Map.of("nr", 5, "x", "y"), userStore.find("fred").orElseThrow().attributes(), "not sent, so unchanged");
		assertTrue(update("fred", "fred", "fred@example.com", Map.of("x", "z")).success());
		assertEquals(Map.of("x", "z"), userStore.find("fred").orElseThrow().attributes(), "one changed, one deleted");
		assertTrue(update("fred", "", "fred@example.com", Map.of()).success());
		assertTrue(userStore.find("fred").isEmpty());
		assertEquals(Map.of(), userStore.find("fred@example.com").orElseThrow().attributes());
		userStore.remove("fred@example.com");
	}

	@Test
	void aProfileChangeLeavesTheUserLoggedIn() throws Exception {
		String token = field(exchange(session), "refresh_token");
		assertTrue(update("alice", "alice", "alice@example.com", Map.of("nr", "5")).success());
		assertSilent(authorize(session, null));
		var claims = SignedJWT.parse(field(refresh(token), "id_token")).getJWTClaimsSet();
		assertEquals(5L, claims.getClaim("nr"), "and the next token has the new values");
	}

	private String addGroup(String name) {
		return groupsController.add(new UserGroupDto(null, name, 0)).id();
	}

	private String groupError(String name) {
		return groupsController.add(new UserGroupDto(null, name, 0)).error();
	}

	private UserResultDto setGroups(String username, List<String> groups) {
		return (UserResultDto) internalUsersController.update(username, new UpdateUserRequestDto(username, "", "", "", null,
				null, null, null, Map.of("groups", "Administrators", "Group_Ids", "x"), groups)).getBody();
	}

	@Test
	void theIdTokenCarriesTheUserGroups() throws Exception {
		assertEquals(List.of(), idToken().getClaim("groups"));
		String family = addGroup(" Family ");
		String work = addGroup("Work");
		String token = field(exchange(session), "refresh_token");
		assertTrue(setGroups("alice", List.of(work, family)).success());
		JWTClaimsSet claims = SignedJWT.parse(field(refresh(token), "id_token")).getJWTClaimsSet();
		assertEquals(List.of("Family", "Work"), claims.getClaim("groups"), "an attribute can't replace it");
		assertEquals(List.of(family, work), claims.getClaim("group_ids"));
		assertFalse(claims.getClaims().containsKey("Group_Ids"));

		groupsController.rename(family, new UserGroupDto(null, "Relatives", 0));
		assertEquals(List.of("Relatives", "Work"), idToken().getClaim("groups"));
		assertEquals(1, groupsController.list().getFirst().users());

		groupsController.remove(work);
		assertEquals(List.of(family), idToken().getClaim("group_ids"));
		assertEquals(1, userStore.find("alice").orElseThrow().groups().size());
		String again = addGroup("Work");
		assertEquals(List.of("alice"), groupsController.setMembers(again, List.of("alice", "admin", "nobody")).getBody());
		assertEquals(List.of("Relatives", "Work"), idToken().getClaim("groups"));
		assertEquals(List.of(), groupsController.setMembers(again, List.of("alice")).getBody(), "nothing changed");
		assertEquals(List.of("alice"), groupsController.setMembers(again, List.of()).getBody());
		assertEquals(404, groupsController.setMembers("Administrators", List.of("alice")).getStatusCode().value());
		assertFalse(again.equals(work));
		assertEquals(List.of(family), idToken().getClaim("group_ids"), "a new group with the old name has nobody in it");

		assertEquals(List.of("A selected user group no longer exists."), setGroups("alice", List.of(work)).errors());
		assertTrue(setGroups("alice", null).success());
		assertEquals(List.of(family), idToken().getClaim("group_ids"), "not sent, so unchanged");
		groupsController.remove(family);
		groupsController.remove(again);
	}

	@Test
	void administratorsCannotBeImitatedOrChanged() {
		assertEquals("That name is already in use.", groupError("administrators "));
		assertEquals("Enter a name.", groupError("  "));
		String id = addGroup("Family");
		assertEquals("That name is already in use.", groupError("FAMILY"));
		assertEquals("That name is already in use.",
				((UserGroupResultDto) groupsController.rename(id, new UserGroupDto(null, "Administrators", 0)).getBody()).error());
		assertEquals(404, groupsController.rename("Administrators", new UserGroupDto(null, "x", 0)).getStatusCode().value());
		assertEquals("That name is already in use.", groupsController.importGroup(new UserGroupDto("some-id", "Administrators", 0)).error());
		groupsController.remove("Administrators");
		groupsController.remove(id);
	}

	@Test
	void anImportedGroupIsMatchedByIdThenByName() {
		String id = addGroup("Family");
		assertEquals(id, groupsController.importGroup(new UserGroupDto(id, "Old name", 0)).id());
		assertEquals(id, groupsController.importGroup(new UserGroupDto("other-id", "family", 0)).id());
		assertEquals("new-id", groupsController.importGroup(new UserGroupDto("new-id", "Work", 0)).id());
		assertEquals("Invalid user group.", groupsController.importGroup(new UserGroupDto("a\nb", "Bad", 0)).error());

		String hash = passwordEncoder.encode(PASSWORD);
		internalUsersController.importUser(new UserExportDto("alice", hash, false, null, null, null, null, Map.of(), List.of(id, "gone")));
		assertEquals(List.of(id), List.copyOf(userStore.find("alice").orElseThrow().groups()));
		internalUsersController.importUser(new UserExportDto("alice", hash, false));
		assertEquals(1, userStore.find("alice").orElseThrow().groups().size(), "an older export leaves the groups alone");
		groupsController.remove(id);
		groupsController.remove("new-id");
	}

	@Test
	void theAdminHasNoProfile() throws Exception {
		AdminUser original = adminUserStore.load();
		adminUserStore.save(new AdminUser("admin", passwordEncoder.encode(PASSWORD), false));
		try {
			assertTrue(update("admin", "admin", "admin@example.com", Map.of("nr", "5")).success());
			assertEquals(List.of("User name must not be blank."), update("admin", "", "admin@example.com", null).errors());
			UserSummaryDto row = (UserSummaryDto) internalUsersController.get("admin").getBody();
			assertEquals(null, row.email());
			assertEquals(null, row.attributes());

			String loginForm = authorize(null, null);
			session = cookieValue(mockMvc.perform(post("/login").param("username", "admin").param("password", PASSWORD)
					.param("authz_id", loginForm.substring(loginForm.indexOf('=') + 1))).andReturn().getResponse().getHeader("Set-Cookie"));
			JWTClaimsSet claims = idToken();
			assertEquals(true, claims.getClaim("is_admin"));
			assertEquals("admin", claims.getClaim("name"));
			assertEquals(List.of("Administrators"), claims.getClaim("groups"));
			assertEquals(List.of(), claims.getClaim("group_ids"));
			assertEquals(null, row.groups());
			for (String absent : List.of("email", "given_name", "family_name", "nr")) {
				assertFalse(claims.getClaims().containsKey(absent), absent);
			}
		} finally {
			adminUserStore.save(original);
		}
	}

	@Test
	void anImportRestoresTheProfileButAnOlderExportLeavesItAlone() {
		String hash = passwordEncoder.encode(PASSWORD);
		assertTrue(internalUsersController.importUser(new UserExportDto("alice", hash, false, null, "Alice", null,
				"alice@example.com", Map.of("nr", 5, "code", "007"))).success());
		User restored = userStore.find("alice").orElseThrow();
		assertEquals("Alice", restored.firstName());
		assertEquals(Map.of("nr", 5, "code", "007"), restored.attributes());

		assertTrue(internalUsersController.importUser(new UserExportDto("alice", hash, false)).success());
		assertEquals("alice@example.com", userStore.find("alice").orElseThrow().email());

		assertTrue(internalUsersController.importUser(new UserExportDto("alice", hash, false, null, null, null, null, Map.of())).success());
		assertEquals(null, userStore.find("alice").orElseThrow().email());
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
