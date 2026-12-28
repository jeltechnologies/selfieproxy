package online.selfieproxy.identityprovider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import jakarta.servlet.http.Cookie;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.AdminUser;
import online.selfieproxy.identityprovider.domain.AdminUserStore;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.ProgramStore;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserGroupStore;
import online.selfieproxy.identityprovider.domain.UserStore;
import online.selfieproxy.identityprovider.internalapi.InternalProgramsController;
import online.selfieproxy.identityprovider.internalapi.InternalUserGroupsController;
import online.selfieproxy.identityprovider.internalapi.InternalUsersController;
import online.selfieproxy.identityprovider.internalapi.dto.ProgramDto;
import online.selfieproxy.identityprovider.internalapi.dto.ProgramResultDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserExportDto;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** What a connected program gets, and everything it must not get. */
@SpringBootTest
@AutoConfigureMockMvc
class ConnectedProgramsTest {

	private static final String VERIFIER = "a-verifier-that-is-long-enough-for-the-pkce-specification";
	private static final String PASSWORD = "correct horse battery staple";
	private static final String SECRET = "a+secret/with:odd%chars";
	private static final String SITE = "https://photos.example.com/callback";
	private static final String SPA = "https://spa.example.com/";
	private static final String ALICE_ID = "11111111-2222-3333-4444-555555555555";

	@TempDir
	private static Path tempDir;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("admin-portal.bootstrap-password", () -> "bootstrap-password");
		registry.add("admin-portal.user-store-path", () -> tempDir.resolve("admin-user.json").toString());
		registry.add("users.store-path", () -> tempDir.resolve("users.json").toString());
		registry.add("programs.store-path", () -> tempDir.resolve("connected-programs.json").toString());
		registry.add("users.groups-store-path", () -> tempDir.resolve("user-groups.json").toString());
		registry.add("sso.client-redirect-uri", () -> "https://proxylistener.example.com/oidc/callback");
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
	private UserGroupStore userGroupStore;
	@Autowired
	private ProgramStore programStore;
	@Autowired
	private AdminUserStore adminUserStore;
	@Autowired
	private PasswordEncoder passwordEncoder;
	@Autowired
	private SsoProperties ssoProperties;
	@Autowired
	private InternalProgramsController programs;
	@Autowired
	private InternalUserGroupsController groups;
	@Autowired
	private InternalUsersController users;

	private final ObjectMapper json = new ObjectMapper();
	private String group;
	private String site;
	private String spa;
	private String worker;
	private Cookie session;

	@BeforeEach
	void setUp() throws Exception {
		programStore.list().forEach(p -> programs.remove(p.id()));
		userStore.list().forEach(u -> userStore.remove(u.username()));
		group = userGroupStore.findOrAdd("group-photos", "photos-user").id();
		userStore.add(new User("alice", passwordEncoder.encode(PASSWORD)).withId(ALICE_ID).withGroups(List.of(group))
				.withProfile("Alice", "Jansen", "alice@example.com", Map.of("nr", 12, "client_id", "x", "Realm_Access", "x", "azp", "x", "Selfieproxy_Clients", "x")));
		site = add(program("photos", "WEBSITE", SECRET, SITE, List.of(group)));
		spa = add(program("archive", "BROWSER", null, SPA, List.of(group)));
		worker = add(program("worker", "SERVICE", SECRET, null, List.of()));
		session = login("alice");
	}

	private static ProgramDto program(String clientId, String type, String secret, String redirect, List<String> groups) {
		return new ProgramDto(null, clientId, type, false, secret, null, secret == null ? null : "encrypted",
				redirect == null ? List.of() : List.of(redirect), redirect == null ? List.of() : List.of("https://photos.example.com/bye"), groups, null, null);
	}

	private String add(ProgramDto program) {
		ProgramResultDto result = programs.add(program);
		assertNull(result.error());
		return result.id();
	}

	private void change(String id, ProgramDto program) {
		assertNull(((ProgramResultDto) programs.change(id, program).getBody()).error());
	}

	private static MockHttpServletRequestBuilder authorizeRequest(String clientId, String redirectUri) {
		return get("/authorize").param("response_type", "code").param("client_id", clientId).param("redirect_uri", redirectUri)
				.param("scope", "openid profile offline_access other").param("state", "s t").param("nonce", "n-1");
	}

	private static MockHttpServletRequestBuilder withPkce(MockHttpServletRequestBuilder request) throws Exception {
		return request.param("code_challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(
				MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.UTF_8)))).param("code_challenge_method", "S256");
	}

	private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request).andReturn().getResponse();
	}

	private Cookie login(String username) throws Exception {
		String form = send(authorizeRequest("photos", SITE)).getRedirectedUrl();
		assertTrue(form.startsWith("/login?"), form);
		String header = send(post("/login").param("username", username).param("password", PASSWORD)
				.param("authz_id", form.substring(form.indexOf('=') + 1))).getHeader("Set-Cookie");
		return new Cookie("selfieproxy_idp_session", header.substring(header.indexOf('=') + 1, header.indexOf(';')));
	}

	private String code(MockHttpServletRequestBuilder request) throws Exception {
		String location = send(request.cookie(session)).getRedirectedUrl();
		assertNotNull(location);
		assertTrue(location.contains("?code=") && location.matches(".*&state=s\\+t&session_state=[^&]+"), location);
		return location.substring(location.indexOf("code=") + 5, location.indexOf("&state="));
	}

	private static String basic(String clientId, String secret) {
		return "Basic " + Base64.getEncoder().encodeToString((java.net.URLEncoder.encode(clientId, StandardCharsets.UTF_8) + ":"
				+ java.net.URLEncoder.encode(secret, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
	}

	private static MockHttpServletRequestBuilder tokenRequest(String grantType, String... params) {
		var request = post("/token").contentType("application/x-www-form-urlencoded").param("grant_type", grantType);
		for (int i = 0; i < params.length; i += 2) {
			request.param(params[i], params[i + 1]);
		}
		return request;
	}

	private JsonNode answer(MockHttpServletRequestBuilder request) throws Exception {
		return json.readTree(send(request).getContentAsString());
	}

	private JsonNode siteTokens() throws Exception {
		return answer(tokenRequest("authorization_code", "code", code(authorizeRequest("photos", SITE)), "redirect_uri", SITE)
				.header("Authorization", basic("photos", SECRET)));
	}

	private JsonNode spaTokens() throws Exception {
		return answer(tokenRequest("authorization_code", "code", code(withPkce(authorizeRequest("archive", SPA))), "redirect_uri", SPA,
				"client_id", "archive", "code_verifier", VERIFIER));
	}

	private JsonNode refreshSite(JsonNode tokens) throws Exception {
		return answer(tokenRequest("refresh_token", "refresh_token", tokens.get("refresh_token").asString(), "client_id", "photos",
				"client_secret", SECRET));
	}

	private JsonNode refreshSpa(JsonNode tokens) throws Exception {
		return answer(tokenRequest("refresh_token", "refresh_token", tokens.get("refresh_token").asString(), "client_id", "archive"));
	}

	private static JWTClaimsSet claims(JsonNode tokens, String token) throws Exception {
		return SignedJWT.parse(tokens.get(token).asString()).getJWTClaimsSet();
	}

	private static void assertError(String error, JsonNode answer) {
		assertEquals(error, answer.path("error").asString("none"));
		assertFalse(answer.has("access_token"));
	}

	@Test
	void aWebsiteGetsTokensOfTheUser() throws Exception {
		JsonNode tokens = siteTokens();
		assertEquals("Bearer", tokens.get("token_type").asString());
		assertEquals("openid profile offline_access", tokens.get("scope").asString());

		JWTClaimsSet id = claims(tokens, "id_token");
		assertEquals(ALICE_ID, id.getSubject());
		assertEquals(List.of("photos"), id.getAudience());
		assertEquals("n-1", id.getClaim("nonce"));
		JWTClaimsSet access = claims(tokens, "access_token");
		assertEquals(ALICE_ID, access.getSubject());
		assertEquals("photos", access.toJSONObject().get("aud"), "one text, not a list");
		for (String extra : List.of("refresh_expires_in", "not-before-policy")) {
			assertTrue(tokens.get(extra).isNumber(), extra);
		}
		assertTrue(tokens.get("refresh_expires_in").asLong() > 0);
		assertEquals(id.getClaim("sid"), tokens.get("session_state").asString());
		assertNull(id.getClaim("selfieproxy_clients"));
		assertEquals(List.of(site), access.getClaim("selfieproxy_clients"));
		for (JWTClaimsSet claims : List.of(id, access)) {
			assertEquals("alice", claims.getClaim("preferred_username"));
			assertEquals(List.of("photos-user"), claims.getClaim("groups"));
			assertEquals(Map.of("roles", List.of("photos-user")), claims.getClaim("realm_access"));
			assertEquals("photos", claims.getClaim("azp"));
			assertEquals(12L, claims.getClaim("nr"));
			for (String absent : List.of("client_id", "is_admin", "group_ids", "Realm_Access", "Selfieproxy_Clients")) {
				assertFalse(claims.getClaims().containsKey(absent), absent);
			}
			long valid = claims.getExpirationTime().toInstant().getEpochSecond() - Instant.now().getEpochSecond();
			assertTrue(valid > 200 && valid <= 300);
		}
		JsonNode refreshed = refreshSite(tokens);
		assertEquals(tokens.get("refresh_token"), refreshed.get("refresh_token"));
		assertEquals("openid profile offline_access", refreshed.get("scope").asString());
		assertNull(claims(refreshed, "id_token").getClaim("nonce"));
	}

	@Test
	void theSecretIsNeeded() throws Exception {
		for (String[] params : new String[][] { { "client_id", "photos" }, { "client_id", "photos", "client_secret", "wrong-secret-wrong" },
				{ "client_id", "unknown", "client_secret", SECRET }, { "client_id", "photos", "client_secret", "" } }) {
			var request = tokenRequest("authorization_code", params).param("code", code(authorizeRequest("photos", SITE))).param("redirect_uri", SITE);
			MockHttpServletResponse response = send(request);
			assertEquals(401, response.getStatus());
			assertTrue(response.getContentAsString().contains("invalid_client"));
		}
		assertEquals(401, send(tokenRequest("client_credentials").header("Authorization", "Basic %%%")).getStatus());
		assertEquals(401, send(tokenRequest("client_credentials", "client_id", "photos").header("Authorization", basic("worker", SECRET))).getStatus());
	}

	@Test
	void aCodeWorksOnceAndOnlyForItsOwnProgramAndAddress() throws Exception {
		String code = code(authorizeRequest("photos", SITE));
		assertError("invalid_grant", answer(tokenRequest("authorization_code", "code", code, "redirect_uri", SITE, "client_id", "archive", "code_verifier", VERIFIER)));
		assertError("invalid_grant", answer(tokenRequest("authorization_code", "code", code(authorizeRequest("photos", SITE)), "redirect_uri", SITE)));
		assertError("invalid_grant", answer(tokenRequest("authorization_code", "code", code(authorizeRequest("photos", SITE)), "redirect_uri", SPA)
				.header("Authorization", basic("photos", SECRET))));
		String used = code(authorizeRequest("photos", SITE));
		for (String expected : new String[] { "none", "invalid_grant" }) {
			assertEquals(expected, answer(tokenRequest("authorization_code", "code", used, "redirect_uri", SITE)
					.header("Authorization", basic("photos", SECRET))).path("error").asString("none"));
		}
	}

	@Test
	void pkceIsCheckedWheneverItWasUsed() throws Exception {
		assertTrue(send(authorizeRequest("archive", SPA).cookie(session)).getRedirectedUrl().startsWith(SPA + "?error=invalid_request"));
		assertTrue(send(authorizeRequest("archive", SPA).param("code_challenge", VERIFIER).param("code_challenge_method", "plain").cookie(session))
				.getRedirectedUrl().startsWith(SPA + "?error=invalid_request"));
		for (String[] params : new String[][] { {}, { "code_verifier", "wrong" } }) {
			var request = tokenRequest("authorization_code", params).param("code", code(withPkce(authorizeRequest("photos", SITE))))
					.param("redirect_uri", SITE).header("Authorization", basic("photos", SECRET));
			assertError("invalid_grant", answer(request));
		}
		assertError("invalid_grant", answer(tokenRequest("authorization_code", "code", code(authorizeRequest("photos", SITE)), "redirect_uri", SITE,
				"code_verifier", VERIFIER).header("Authorization", basic("photos", SECRET))));
		assertTrue(answer(tokenRequest("authorization_code", "code", code(withPkce(authorizeRequest("photos", SITE))), "redirect_uri", SITE,
				"code_verifier", VERIFIER).header("Authorization", basic("photos", SECRET))).has("access_token"));
	}

	@Test
	void anUnknownProgramOrAddressIsNeverRedirectedTo() throws Exception {
		for (var request : List.of(authorizeRequest("unknown", SITE), authorizeRequest("photos", "https://evil.com/callback"),
				authorizeRequest("photos", SITE + "/x"), authorizeRequest("worker", SITE), authorizeRequest("selfieproxy", SITE))) {
			MockHttpServletResponse response = send(request.cookie(session));
			assertEquals(400, response.getStatus());
			assertNull(response.getRedirectedUrl());
		}
	}

	@Test
	void promptIsFollowed() throws Exception {
		assertEquals(SITE + "?error=login_required&state=s+t", send(authorizeRequest("photos", SITE).param("prompt", "none")).getRedirectedUrl());
		code(authorizeRequest("photos", SITE).param("prompt", "none"));
		assertTrue(send(authorizeRequest("photos", SITE).param("prompt", "login").cookie(session)).getRedirectedUrl().startsWith("/login?"));
		userStore.setGroupMembers(group, List.of());
		assertEquals(SITE + "?error=access_denied&state=s+t",
				send(authorizeRequest("photos", SITE).param("prompt", "none").cookie(session)).getRedirectedUrl());
	}

	@Test
	void aUserNeedsOneOfTheGroups() throws Exception {
		JsonNode tokens = siteTokens();
		JsonNode spaTokens = spaTokens();
		String code = code(authorizeRequest("photos", SITE));
		userStore.setGroupMembers(group, List.of());
		MockHttpServletResponse response = send(authorizeRequest("photos", SITE).cookie(session));
		assertEquals(403, response.getStatus());
		assertTrue(response.getContentAsString().contains("does not have access"));
		assertTrue(response.getContentAsString().contains("photos"));
		assertError("invalid_grant", refreshSite(tokens));
		assertError("invalid_grant", refreshSpa(spaTokens));
		assertError("invalid_grant", answer(tokenRequest("authorization_code", "code", code, "redirect_uri", SITE).header("Authorization", basic("photos", SECRET))));
	}

	@Test
	void theAdminMayUseEveryProgram() throws Exception {
		adminUserStore.save(new AdminUser("admin", passwordEncoder.encode(PASSWORD), false));
		String id = adminUserStore.load().id();
		groups.remove(group);
		assertEquals(List.of(), programStore.find(site).orElseThrow().groups());
		session = login("admin");
		JWTClaimsSet claims = claims(siteTokens(), "access_token");
		assertEquals(id, claims.getSubject());
		assertEquals(List.of("Administrators"), claims.getClaim("groups"));
	}

	@Test
	void aProgramLogsInAsItself() throws Exception {
		JsonNode tokens = answer(tokenRequest("client_credentials").header("Authorization", basic("worker", SECRET)));
		JWTClaimsSet claims = claims(tokens, "access_token");
		assertEquals("service-account-worker", claims.getSubject());
		assertEquals("worker", claims.getClaim("client_id"));
		assertEquals(List.of("worker", "archive", "photos"), claims.getAudience());
		assertEquals(List.of(worker, spa, site), claims.getClaim("selfieproxy_clients"));
		assertFalse(tokens.has("refresh_token") || tokens.has("id_token"));

		assertError("unauthorized_client", answer(tokenRequest("client_credentials").header("Authorization", basic("photos", SECRET))));
		assertError("unauthorized_client", answer(tokenRequest("client_credentials", "client_id", "archive")));
		assertError("unauthorized_client", answer(tokenRequest("client_credentials")));
		assertError("unsupported_grant_type", answer(tokenRequest("password").header("Authorization", basic("photos", SECRET))));
		change(site, new ProgramDto(null, "photos", "WEBSITE", true, null, null, null, List.of(SITE), List.of(), List.of(group), null, null));
		assertTrue(answer(tokenRequest("client_credentials").header("Authorization", basic("photos", SECRET))).has("access_token"));
	}

	@Test
	void aTokenOfAUserIsOnlyForItsOwnProgram() throws Exception {
		add(program("closed", "WEBSITE", SECRET, "https://closed.example.com/cb", List.of()));
		add(program("api", "SERVICE", SECRET, null, List.of()));
		assertEquals(List.of("archive"), claims(spaTokens(), "access_token").getAudience());
		assertEquals(List.of(spa), claims(spaTokens(), "access_token").getClaim("selfieproxy_clients"));
		assertEquals(List.of("archive"), claims(spaTokens(), "id_token").getAudience());
		assertTrue(claims(answer(tokenRequest("client_credentials").header("Authorization", basic("worker", SECRET))), "access_token")
				.getAudience().contains("closed"), "a program that logs in as itself isn't limited by user groups");
		adminUserStore.save(new AdminUser("admin", passwordEncoder.encode(PASSWORD), false));
		session = login("admin");
		assertEquals(List.of(spa), claims(spaTokens(), "access_token").getClaim("selfieproxy_clients"));
	}

	@Test
	void aRefreshTokenIsAJwtThatOnlyWorksHere() throws Exception {
		JsonNode tokens = siteTokens();
		JWTClaimsSet refresh = claims(tokens, "refresh_token");
		assertEquals("Refresh", refresh.getClaim("typ"));
		assertEquals(ALICE_ID, refresh.getSubject());
		assertEquals(List.of(refresh.getIssuer()), refresh.getAudience());
		assertEquals(tokens.get("session_state").asString(), refresh.getClaim("sid"));
		assertTrue(refresh.getExpirationTime().after(new java.util.Date()));
		assertEquals(401, send(get("/userinfo").header("Authorization", "Bearer " + tokens.get("refresh_token").asString())).getStatus());
		assertTrue(answer(tokenRequest("refresh_token", "refresh_token", refresh.getJWTID()).header("Authorization", basic("photos", SECRET)))
				.has("access_token"), "one from before they were JWTs");
		String changed = tokens.get("refresh_token").asString().replaceFirst("\\.", ".x");
		assertError("invalid_grant", answer(tokenRequest("refresh_token", "refresh_token", changed).header("Authorization", basic("photos", SECRET))));
		assertError("invalid_grant", answer(tokenRequest("refresh_token", "refresh_token", tokens.get("access_token").asString())
				.header("Authorization", basic("photos", SECRET))));
	}

	@Test
	void refreshTokensInTheBrowserAreReplaced() throws Exception {
		JsonNode first = spaTokens();
		JsonNode second = refreshSpa(first);
		assertNotEquals(first.get("refresh_token"), second.get("refresh_token"));
		assertTrue(refreshSpa(first).has("access_token"), "at the same time");
		JsonNode site = siteTokens();

		moveBack("replacedAt", 60);
		assertError("invalid_grant", refreshSpa(first));
		assertError("invalid_grant", refreshSpa(second));
		assertTrue(refreshSite(site).has("access_token"), "other programs keep theirs");
	}

	@Test
	void refreshEndsWithTheLoginsLimits() throws Exception {
		JsonNode tokens = siteTokens();
		assertTrue(refreshSite(tokens).has("access_token"));
		moveBack("lastUsed", 31 * 60);
		assertError("invalid_grant", refreshSite(tokens));
		session = login("alice");
		tokens = siteTokens();
		moveBack("authenticatedAt", 601 * 60);
		assertError("invalid_grant", refreshSite(tokens));
	}

	/** Sets every time in the file with this name back, as if that long had passed. */
	private void moveBack(String field, long seconds) throws Exception {
		Path file = Path.of(ssoProperties.sessionStorePath());
		String content = java.util.regex.Pattern.compile("(\"" + field + "\"\\s*:\\s*\")([^\"]+)\"").matcher(Files.readString(file))
				.replaceAll(m -> m.group(1) + Instant.parse(m.group(2)).minusSeconds(seconds) + "\"");
		Files.writeString(file, content);
		org.springframework.test.util.ReflectionTestUtils.invokeMethod(idpSessionService, "load");
	}

	@Autowired
	private IdpSessionService idpSessionService;

	@Test
	void refreshTokensOnlyWorkForTheirOwnProgram() throws Exception {
		String token = siteTokens().get("refresh_token").asString();
		assertError("invalid_grant", answer(tokenRequest("refresh_token", "refresh_token", token)));
		assertError("invalid_grant", answer(tokenRequest("refresh_token", "refresh_token", token, "client_id", "archive")));
	}

	@Test
	void clientIdAndSecretCanBeChanged() throws Exception {
		JsonNode tokens = siteTokens();
		String newSecret = "another-secret-entirely";
		change(site, program("photos-2", "WEBSITE", newSecret, SITE, List.of(group)));
		assertError("invalid_client", answer(tokenRequest("client_credentials").header("Authorization", basic("photos", SECRET))));
		assertError("invalid_client", refreshSite(tokens));
		JsonNode refreshed = answer(tokenRequest("refresh_token", "refresh_token", tokens.get("refresh_token").asString())
				.header("Authorization", basic("photos-2", newSecret)));
		assertEquals(List.of("photos-2"), claims(refreshed, "access_token").getAudience());
		assertEquals(List.of("worker", "archive", "photos-2"),
				claims(answer(tokenRequest("client_credentials").header("Authorization", basic("worker", SECRET))), "access_token").getAudience());

		change(site, program("photos-2", "WEBSITE", null, SITE, List.of(group)));
		assertEquals("encrypted", programStore.find(site).orElseThrow().encryptedSecret());
		assertTrue(answer(tokenRequest("refresh_token", "refresh_token", tokens.get("refresh_token").asString())
				.header("Authorization", basic("photos-2", newSecret))).has("access_token"), "secret unchanged");
		programs.remove(site);
		assertFalse(Files.readString(Path.of(ssoProperties.sessionStorePath())).contains(site));
	}

	@Test
	void impossibleProgramsAreRefused() {
		assertEquals("That client ID is already in use.", programs.add(program("selfieproxy", "WEBSITE", SECRET, SITE, List.of())).error());
		assertEquals("That client ID is already in use.", programs.add(new ProgramDto(null, "PHOTOS", "WEBSITE", false, SECRET, null, null,
				List.of(SITE), null, null, null, null)).error());
		assertEquals("Enter a client secret.", programs.add(program("x", "WEBSITE", null, SITE, List.of())).error());
		assertEquals("Enter a redirect URI.", programs.add(program("x", "BROWSER", null, null, List.of())).error());
		assertEquals("Select a type.", programs.add(program("x", "OTHER", null, SITE, List.of())).error());
		assertEquals("*.com is not a valid address.", programs.add(program("x", "BROWSER", null, "*.com", List.of())).error());
		assertNotNull(programs.add(program("x", "SERVICE", "short", null, List.of())).error());
	}

	@Test
	void anImportedProgramKeepsItsSecretAndNeverChangesAnExistingOne() throws Exception {
		ProgramDto exported = programs.list().stream().filter(p -> p.id().equals(site)).findFirst().orElseThrow();
		assertNull(exported.secret());
		programs.remove(site);
		assertEquals(site, programs.importProgram(exported).id());
		assertTrue(siteTokens().has("access_token"));
		assertEquals(site, programs.importProgram(new ProgramDto("other-id", "photos", "SERVICE", false, null, exported.secretHash(), null,
				null, null, null, null, null)).id());
		assertEquals("WEBSITE", programStore.find(site).orElseThrow().type().name());
		assertNotNull(programs.importProgram(new ProgramDto("other-id", "new", "SERVICE", false, null, "plain", null, null, null, null, null, null)).error());
	}

	@Test
	void aUsersIdSurvivesARestore() {
		UserExportDto exported = users.export().getFirst();
		assertEquals(ALICE_ID, exported.id());
		userStore.remove("alice");
		assertTrue(users.importUser(exported).success());
		assertEquals(ALICE_ID, userStore.find("alice").orElseThrow().id());
	}

	@Test
	void userInfoOnlyTakesAccessTokens() throws Exception {
		JsonNode tokens = siteTokens();
		JsonNode user = answer(get("/userinfo").header("Authorization", "Bearer " + tokens.get("access_token").asString()));
		assertEquals(ALICE_ID, user.get("sub").asString());
		assertEquals("alice@example.com", user.get("email").asString());
		assertEquals("photos-user", user.get("groups").get(0).asString());
		String service = answer(tokenRequest("client_credentials").header("Authorization", basic("worker", SECRET))).get("access_token").asString();
		String access = tokens.get("access_token").asString();
		for (String refused : List.of(tokens.get("id_token").asString(), service, "x", access.substring(0, access.lastIndexOf('.')) + ".AAAA")) {
			assertEquals(401, send(get("/userinfo").header("Authorization", "Bearer " + refused)).getStatus());
		}
		assertEquals(401, send(get("/userinfo")).getStatus());
		userStore.setDisabled("alice", true);
		assertEquals(401, send(get("/userinfo").header("Authorization", "Bearer " + access)).getStatus());
	}

	@Test
	void keycloaksPathsWorkToo() throws Exception {
		String keycloak = "/protocol/openid-connect";
		String code = code(get(keycloak + "/auth").param("response_type", "code").param("client_id", "photos").param("redirect_uri", SITE)
				.param("scope", "openid").param("state", "s t"));
		JsonNode tokens = answer(post(keycloak + "/token").contentType("application/x-www-form-urlencoded").param("grant_type", "authorization_code")
				.param("code", code).param("redirect_uri", SITE).header("Authorization", basic("photos", SECRET)));
		JsonNode refreshed = answer(post(keycloak + "/token").contentType("application/x-www-form-urlencoded").param("grant_type", "refresh_token")
				.param("refresh_token", tokens.get("refresh_token").asString()).param("client_id", "photos").param("client_secret", SECRET));
		assertEquals(ALICE_ID, answer(get(keycloak + "/userinfo").header("Authorization", "Bearer " + refreshed.get("access_token").asString()))
				.get("sub").asString());
		assertEquals(answer(get("/jwks.json")), answer(get(keycloak + "/certs")));
		assertEquals("https://spa.example.com", send(options(keycloak + "/token").header("Origin", "https://spa.example.com")
				.header("Access-Control-Request-Method", "POST")).getHeader("Access-Control-Allow-Origin"));
		assertEquals(200, send(get(keycloak + "/logout").param("id_token_hint", tokens.get("id_token").asString())).getStatus());
		assertError("invalid_grant", refreshSite(refreshed));
	}

	@Test
	void onlyPagesOfABrowserProgramMayAskForTokens() throws Exception {
		for (String[] expected : new String[][] { { "https://spa.example.com", "https://spa.example.com" }, { "https://photos.example.com", null },
				{ "https://evil.com", null }, { "null", null } }) {
			assertEquals(expected[1], send(options("/token").header("Origin", expected[0]).header("Access-Control-Request-Method", "POST"))
					.getHeader("Access-Control-Allow-Origin"));
			MockHttpServletResponse response = send(tokenRequest("refresh_token").header("Origin", expected[0]));
			assertEquals(expected[1], response.getHeader("Access-Control-Allow-Origin"));
			assertNull(response.getHeader("Access-Control-Allow-Credentials"));
		}
		assertEquals("*", send(get("/.well-known/openid-configuration").header("Origin", "https://evil.com")).getHeader("Access-Control-Allow-Origin"));
		assertNull(send(get("/login").param("authz_id", "x").header("Origin", "https://spa.example.com")).getHeader("Access-Control-Allow-Origin"));
	}

	@Test
	void aProgramCanLogTheUserOut() throws Exception {
		JsonNode tokens = siteTokens();
		String idToken = tokens.get("id_token").asString();
		String bye = "https://photos.example.com/bye";
		assertEquals(bye + "?state=x", send(get("/logout").param("id_token_hint", idToken).param("post_logout_redirect_uri", bye).param("state", "x"))
				.getRedirectedUrl());
		assertError("invalid_grant", refreshSite(tokens));
		assertTrue(send(authorizeRequest("photos", SITE).cookie(session)).getRedirectedUrl().startsWith("/login?"));

		assertEquals(bye, send(get("/logout").param("client_id", "photos").param("post_logout_redirect_uri", bye)).getRedirectedUrl());
		for (var request : List.of(get("/logout").param("client_id", "photos").param("post_logout_redirect_uri", "https://evil.com/"),
				get("/logout").param("client_id", "archive").param("id_token_hint", idToken).param("post_logout_redirect_uri", bye),
				get("/logout").param("post_logout_redirect_uri", bye), get("/logout"))) {
			MockHttpServletResponse response = send(request);
			assertNull(response.getRedirectedUrl());
			assertEquals(200, response.getStatus());
		}
	}

	@Test
	void theLoginPageShowsTheNameOfTheProgram() throws Exception {
		String form = send(authorizeRequest("photos", SITE)).getRedirectedUrl();
		assertTrue(send(get(form)).getContentAsString().contains("photos"));
	}
}
