package online.selfieproxy.portal.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import online.selfieproxy.portal.security.NetworkServiceCredentialCipher;

/**
 * The authentication exceptions have to arrive at boringproxy on the tunnel itself -- a list that
 * stops at the portal protects nothing and, worse, reads on the edit page as though it were in
 * force. boringproxy keeps them as one JSON text rather than a list, so its agents can still
 * compare tunnels by value (see database.go's Tunnel and agent.go's SyncTunnels).
 */
class TunnelMapperTest {

	@TempDir
	private Path tempDir;

	private TunnelMapper mapper() {
		return new TunnelMapper(cipher());
	}

	private NetworkServiceCredentialCipher cipher() {
		return new NetworkServiceCredentialCipher(tempDir.resolve("key").toString());
	}

	private Server serverWith(WebAuthMethod method, List<AuthException> exceptions) {
		return new Server("music", "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTPS, 443, method, null, null, null, null, exceptions, List.of(), null, null, null),
				null, null, null);
	}

	/** Also when the server itself isn't protected. */
	@Test
	void exceptionsReachTheWebTunnelWithOnlyWhatTheirMethodUses() {
		String secret = cipher().encrypt("s3cret");
		List<AuthException> exceptions = List.of(
				AuthException.open("/open/*"),
				new AuthException("/sso/*", WebAuthMethod.SSO, "u", secret, "X-Key", secret, List.of("g1", "g2"), "page", "Name", null),
				new AuthException("/basic/*", WebAuthMethod.BASIC, "u", secret, "X-Key", secret, List.of("g1"), null, null, null),
				new AuthException("/token/*", WebAuthMethod.TOKEN, "u", secret, "X-Key", secret, List.of("g1"), null, null, null),
				new AuthException("/key/*", WebAuthMethod.TOKEN, null, null, "authorization", secret, null, null, null, null),
				new AuthException("/lost/*", WebAuthMethod.TOKEN, null, null, null, null, null, null, null, null));
		for (WebAuthMethod method : List.of(WebAuthMethod.SSO, WebAuthMethod.NONE)) {
			assertEquals("""
					[{"path":"/open/*","method":"none"},\
					{"path":"/sso/*","method":"sso","sso_groups":"g1\\ng2"},\
					{"path":"/basic/*","method":"basic","username":"u","password":"s3cret"},\
					{"path":"/token/*","method":"token","token_header":"X-Key","token_value":"s3cret"},\
					{"path":"/key/*","method":"token","token_value":"s3cret"},\
					{"path":"/lost/*","method":"token"}]""",
					mapper().tunnelPlans(serverWith(method, exceptions), "admin").get(ServerProtocol.WEB).request().authExceptions());
		}
	}

	@Test
	void onlyAnUnusualApiKeyHeaderReachesTheWebTunnel() {
		String secret = cipher().encrypt("s3cret");
		for (String header : new String[] {null, "Authorization", "X-Api-Key", "X-Token"}) {
			Server server = new Server("a", "example.com", "home", "127.0.0.1",
					new WebConfig(Protocol.HTTPS, 443, WebAuthMethod.TOKEN, null, null, header, secret, null), null, null, null);
			var request = mapper().tunnelPlans(server, "admin").get(ServerProtocol.WEB).request();
			assertEquals("X-Token".equals(header) ? "X-Token" : null, request.tokenHeader());
			assertEquals("s3cret", request.tokenValue());
		}
	}

	@Test
	void userGroupsReachBoringproxyOnlyWithTheSelfieProxyLogin() {
		for (WebAuthMethod method : WebAuthMethod.values()) {
			Server server = serverWith(method, null).mapUserGroups(groups -> List.of("g1", "g2"));
			String sent = mapper().tunnelPlans(server, "admin").get(ServerProtocol.WEB).request().ssoGroups();
			assertEquals(method == WebAuthMethod.SSO ? "g1\ng2" : null, sent);
			assertEquals(List.of("g1", "g2"), server.withoutSecrets().web().groups());
		}
		assertNull(mapper().tunnelPlans(serverWith(WebAuthMethod.SSO, null), "admin").get(ServerProtocol.WEB).request().ssoGroups());
	}

	@Test
	void anOidcClientReplacesTheUserGroupsOfTheTunnel() {
		for (WebAuthMethod method : WebAuthMethod.values()) {
			Server server = new Server("music", "example.com", "home", "127.0.0.1",
					new WebConfig(Protocol.HTTPS, 443, method, null, null, null, null, null, List.of("g1"), null, null, "client-1"), null, null, null);
			server = server.mapUserGroups(groups -> groups).mapLoginPages(page -> page).withoutSecrets();
			var request = mapper().tunnelPlans(server, "admin").get(ServerProtocol.WEB).request();
			boolean sso = method == WebAuthMethod.SSO;
			assertEquals(sso, request.ssoProtect());
			assertEquals(sso ? "client-1" : null, request.oidcClient());
			assertNull(request.ssoGroups());

			request = mapper().tunnelPlans(server.mapOidcClient(client -> null), "admin").get(ServerProtocol.WEB).request();
			assertEquals(sso, request.ssoProtect());
			assertNull(request.oidcClient());
			assertEquals(sso ? "g1" : null, request.ssoGroups());
		}
	}

	@Test
	void anExceptionCanHaveItsOwnOidcClient() {
		List<AuthException> exceptions = List.of(
				new AuthException("/a/*", WebAuthMethod.SSO, null, null, null, null, List.of("g1"), null, null, "client-1"),
				new AuthException("/b/*", WebAuthMethod.NONE, null, null, null, null, List.of("g1"), null, null, "client-1"));
		Server server = serverWith(WebAuthMethod.SSO, exceptions).mapUserGroups(groups -> groups).mapLoginPages(page -> page).withoutSecrets();
		assertEquals("[{\"path\":\"/a/*\",\"method\":\"sso\",\"oidc_client\":\"client-1\"},{\"path\":\"/b/*\",\"method\":\"none\"}]",
				mapper().tunnelPlans(server, "admin").get(ServerProtocol.WEB).request().authExceptions());
		assertEquals("[{\"path\":\"/a/*\",\"method\":\"sso\",\"sso_groups\":\"g1\"},{\"path\":\"/b/*\",\"method\":\"none\"}]",
				mapper().tunnelPlans(server.mapOidcClient(client -> null), "admin").get(ServerProtocol.WEB).request().authExceptions());
	}

	/** Otherwise changing the name would recreate the tunnel. */
	@Test
	void theLoginPageDoesNotChangeTheTunnel() {
		Server named = new Server("music", "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTPS, 443, WebAuthMethod.SSO, null, null, null, null, null, null, "music1", "Music", null),
				null, null, null);

		assertEquals(mapper().tunnelPlans(serverWith(WebAuthMethod.SSO, null), "admin"), mapper().tunnelPlans(named, "admin"));
		assertEquals("music1", named.mapUserGroups(groups -> List.of("g1")).withoutSecrets().web().loginPageId());
		assertEquals("Music", named.mapUserGroups(groups -> List.of("g1")).withoutSecrets().web().loginPageName());
	}

	@Test
	void anEmptyListSendsNothingAtAll() {
		TunnelMapper.ProtocolTunnel plan = mapper()
				.tunnelPlans(serverWith(WebAuthMethod.SSO, List.of()), "admin")
				.get(ServerProtocol.WEB);

		assertNull(plan.request().authExceptions());
	}
}
