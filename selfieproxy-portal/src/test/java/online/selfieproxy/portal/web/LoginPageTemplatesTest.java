package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import online.selfieproxy.portal.boringproxy.AgentStatusService;
import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.boringproxy.CertRenewalStatusService;
import online.selfieproxy.portal.config.BoringProxyProperties;
import online.selfieproxy.portal.config.ThisServerAgentProperties;
import online.selfieproxy.portal.domain.DomainService;
import online.selfieproxy.portal.domain.GatewayPortsChecker;
import online.selfieproxy.portal.domain.HiddenTunnelFqdnAssigner;
import online.selfieproxy.portal.domain.LastUsedServerDefaultsStore;
import online.selfieproxy.portal.domain.BuiltInLanguages;
import online.selfieproxy.portal.domain.AuthException;
import online.selfieproxy.portal.domain.LoginLanguageStore;
import online.selfieproxy.portal.domain.LoginLanguageText;
import online.selfieproxy.portal.domain.LoginPage;
import online.selfieproxy.portal.domain.LoginPageImageStore;
import online.selfieproxy.portal.domain.LoginPageStore;
import online.selfieproxy.portal.domain.Protocol;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.domain.TerminalConfig;
import online.selfieproxy.portal.domain.TunnelMapper;
import online.selfieproxy.portal.domain.TunnelRepairService;
import online.selfieproxy.portal.domain.WebAuthMethod;
import online.selfieproxy.portal.domain.WebConfig;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.LoginLanguageDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
import online.selfieproxy.portal.security.NetworkServiceCredentialCipher;

/** The pages that show login pages, as HTML. */
@WebMvcTest({LoginPagesController.class, LanguagesController.class, ServerController.class})
class LoginPageTemplatesTest {

	@Autowired
	private MockMvc mockMvc;
	@MockitoBean
	private LoginPageStore loginPageStore;
	@MockitoBean
	private LoginLanguageStore loginLanguageStore;
	@MockitoBean
	private BuiltInLanguages builtInLanguages;
	@MockitoBean
	private LoginPageImageStore loginPageImageStore;
	@MockitoBean
	private ServerStore serverStore;
	@MockitoBean(name = "certRenewalStatusService")
	private CertRenewalStatusService certRenewalStatusService;
	@MockitoBean
	private BoringProxyClient boringProxyClient;
	@MockitoBean
	private TunnelMapper tunnelMapper;
	@MockitoBean
	private BoringProxyProperties boringProxyProperties;
	@MockitoBean
	private NetworkServiceCredentialCipher cipher;
	@MockitoBean
	private ThisServerAgentProperties thisServerAgentProperties;
	@MockitoBean
	private DomainService domainService;
	@MockitoBean
	private AgentStatusService agentStatusService;
	@MockitoBean
	private LastUsedServerDefaultsStore lastUsedServerDefaultsStore;
	@MockitoBean
	private HiddenTunnelFqdnAssigner fqdnAssigner;
	@MockitoBean
	private GatewayPortsChecker gatewayPortsChecker;
	@MockitoBean
	private TunnelRepairService tunnelRepairService;
	@MockitoBean
	private IdentityProviderClient identityProviderClient;

	@BeforeEach
	void setUp() {
		LoginPage page = new LoginPage("family1", "The \"family\"", false, true, "family1-light.png", null);
		when(loginPageStore.list()).thenReturn(List.of(page));
		when(loginPageStore.find("family1")).thenReturn(page);
		LoginLanguageText french = new LoginLanguageText("L'été <b>", "a", "b", "c", "d", "e", "f", "g", "h", "i", "j");
		when(loginLanguageStore.list()).thenReturn(Map.of("fr", french));
		when(builtInLanguages.list()).thenReturn(List.of(new LoginLanguageDto("English", List.of("en", "en-US"))));
		when(builtInLanguages.contains("en")).thenReturn(true);
		when(loginLanguageStore.find("fr")).thenReturn(french);
		when(certRenewalStatusService.failures()).thenReturn(Map.of());
		when(thisServerAgentProperties.agentName()).thenReturn("internal");
		when(boringProxyProperties.primaryDomain()).thenReturn("example.com");
	}

	private String page(String url) throws Exception {
		var response = mockMvc.perform(get(url).header("X-Selfieproxy-Sso-Verified", "true")).andReturn().getResponse();
		assertEquals(200, response.getStatus());
		return response.getContentAsString();
	}

	@Test
	void onlyTheDefaultLoginPageHasNoEditButton() throws Exception {
		String page = page("/login-pages");
		assertTrue(page.contains("<td>Default</td>"), page);
		assertEquals(2, page.split("class=\"button-small\"").length, page);
		assertTrue(page.contains("/login-pages/family1/edit"), page);
	}

	@Test
	void theEditPageHasOnlyWhatIsNotInALanguage() throws Exception {
		String edit = page("/login-pages/family1/edit");
		assertTrue(edit.contains("value=\"The &quot;family&quot;\""), edit);
		assertTrue(edit.contains("removeBackgroundLight"), edit);
		assertFalse(edit.contains("removeBackgroundDark"), edit);
		assertFalse(edit.contains("language-"), edit);
		assertTrue(page("/login-pages/new").contains("action=\"/login-pages/new\""));
	}

	@Test
	void onlyAddedLanguagesCanBeEdited() throws Exception {
		String list = page("/languages");
		assertTrue(list.contains("<td>en, en-US</td>"), list);
		assertTrue(list.contains("/languages/fr/edit"), list);
		assertFalse(list.contains("/languages/en/edit"), list);
		assertTrue(list.contains("<td>French - français</td>"), list);

		String french = page("/languages/fr/edit");
		assertTrue(french.contains("value=\"L&#39;été &lt;b&gt;\""), french);
		assertTrue(french.contains("English: Welcome to"), french);
		assertTrue(french.contains("id=\"remove-button\""), french);
		assertFalse(french.contains("language-overlay"), french);
		assertFalse(page("/languages/new").contains("remove-button"));

		String add = page("/languages/new");
		assertTrue(add.contains("data-code=\"pt-BR\""), add);
		assertFalse(add.contains("data-code=\"fr\""), add);
		assertFalse(add.contains("data-code=\"en\""), add);
		assertEquals(12, add.split("dir=\"auto\"").length);
		String renderedPage = System.getProperty("rendered.page");
		if (renderedPage != null) {
			java.nio.file.Files.writeString(java.nio.file.Path.of(renderedPage), add);
		}
	}

	@Test
	void theServersLoginPageIsSelected() throws Exception {
		Server server = new Server("a", "example.com", "home", "127.0.0.1", new WebConfig(Protocol.HTTP, 80, WebAuthMethod.SSO,
				null, null, null, null, null, null, "family1", "A & B", null), null, null, null);
		when(serverStore.find(any())).thenReturn(server);
		String page = page("/servers/a.example.com/edit");
		assertTrue(page.contains("<option value=\"\">Default</option>"), page);
		assertTrue(page.matches("(?s).*<option value=\"family1\"\\s+selected=\"selected\">The &quot;family&quot;</option>.*"), page);
		assertTrue(page.contains("value=\"A &amp; B\""), page);
		assertFalse(page("/servers/new").contains("value=\"family1\" selected"));
	}

	@Test
	void exceptionsAreShownWithTheirOwnSettings() throws Exception {
		when(identityProviderClient.listUserGroups()).thenReturn(List.of(new UserGroupDto("g1", "Family", 1), new UserGroupDto("g2", "Work", 1)));
		when(serverStore.find(any())).thenReturn(new Server("a", "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 80, WebAuthMethod.NONE, null, null, null, null, List.of(
						new AuthException("/admin/*", WebAuthMethod.BASIC, "alice", "stored-cipher", null, null, null, null, null, null),
						new AuthException("/family/*", WebAuthMethod.SSO, null, null, null, null, List.of("g2"), "family1", "Family part", null))),
				null, null, null));
		String page = page("/servers/a.example.com/edit");
		assertFalse(page.contains("stored-cipher"), page);
		assertTrue(page.matches("(?s).*originalPath\"\\s+value=\"/admin/\\*\".*"), page);
		assertTrue(page.matches("(?s).*name=\"webAuthExceptions\\[0]\\.basicPassword\"[^>]*data-stored=\"true\".*"), page);
		assertTrue(page.contains("value=\"Family part\""), page);
		assertTrue(page.contains("name=\"webAuthExceptions[INDEX].path\""), page);
		assertTrue(page.matches("(?s).*name=\"webAuthExceptions\\[1]\\.groups\"[^>]*value=\"g2\"[^>]*checked.*"), page);
		assertTrue(page.contains("name=\"webAuth.basicUsername\""), page);
		write("rendered.server", page);
	}

	@Test
	void aServerWithoutWebCanBeEdited() throws Exception {
		when(serverStore.find(any())).thenReturn(new Server("a", "example.com", "home", "127.0.0.1", null,
				new TerminalConfig("ssh.example.com", 22, null, "alice", null), null, null));
		String page = page("/servers/a.example.com/edit");
		assertFalse(page.contains("webAuthExceptions[0]"), page);
		assertTrue(page.contains("webAuthExceptions[INDEX].path"), page);
		assertTrue(page.contains("</html>"), page);
	}

	@Test
	void theHeaderNameIsOnlyShownForAnUnusualApiKeyHeader() throws Exception {
		assertFalse(page("/servers/new").contains("tokenHeaderName"));
		when(serverStore.find(any())).thenReturn(new Server("a", "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 80, WebAuthMethod.TOKEN, null, null, "Authorization", "stored-cipher", List.of(
						new AuthException("/api/*", WebAuthMethod.TOKEN, null, null, "X-Token", "stored-cipher", null, null, null, null))),
				null, null, null));
		String page = page("/servers/a.example.com/edit");
		assertFalse(page.contains("stored-cipher"), page);
		assertFalse(page.contains("name=\"webAuth.tokenHeaderName\""), page);
		assertTrue(page.matches("(?s).*name=\"webAuthExceptions\\[0]\\.tokenHeaderName\"\\s+value=\"X-Token\".*"), page);
	}

	@Test
	void anApiKeyNeedsNoHeaderNameAndIsKeptWhenLeftBlank() throws Exception {
		when(serverStore.find(any())).thenReturn(new Server("a", "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 80, WebAuthMethod.TOKEN, null, null, "Authorization", "stored", null), null, null, null));
		Server saved = submit("/servers/a.example.com", "webAuth.method", "TOKEN", "webAuth.tokenValue", "");
		assertEquals(null, saved.web().tokenHeaderName());
		assertEquals("stored", saved.web().tokenValue());
	}

	private static void write(String property, String page) throws Exception {
		if (System.getProperty(property) != null) {
			java.nio.file.Files.writeString(java.nio.file.Path.of(System.getProperty(property)), page);
		}
	}

	private Server submit(String url, String... params) throws Exception {
		when(cipher.encrypt(any())).thenAnswer(invocation -> "encrypted " + invocation.getArgument(0));
		when(domainService.exists("example.com")).thenReturn(true);
		when(tunnelMapper.fqdn(any())).thenReturn("a.example.com");
		var request = post(url).header("X-Selfieproxy-Sso-Verified", "true").param("subdomain", "a").param("domain", "example.com")
				.param("homelabName", "home").param("host", "127.0.0.1").param("webEnabled", "true").param("webPort", "80");
		for (int i = 0; i < params.length; i += 2) {
			request.param(params[i], params[i + 1]);
		}
		var response = mockMvc.perform(request).andReturn().getResponse();
		if (response.getStatus() != 302) {
			throw new AssertionError(response.getContentAsString());
		}
		var saved = org.mockito.ArgumentCaptor.forClass(Server.class);
		org.mockito.Mockito.verify(serverStore, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
		return saved.getValue();
	}

	@Test
	void exceptionsAreSavedAndKeepTheirPasswordWhenTheAddressChanges() throws Exception {
		when(identityProviderClient.listUserGroups()).thenReturn(List.of(new UserGroupDto("g1", "Family", 1), new UserGroupDto("g2", "Work", 1)));
		when(serverStore.find(any())).thenReturn(new Server("a", "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 80, WebAuthMethod.NONE, null, null, null, null, List.of(
						new AuthException("/old/*", WebAuthMethod.BASIC, "alice", "stored", null, null, null, null, null, null))),
				null, null, null));
		// 1 was removed from the page, 4 is the blank row at the end.
		Server saved = submit("/servers/a.example.com", "webGroupsShown", "true", "webAuth.method", "NONE",
				"webAuthExceptions[0].path", "/new/**", "webAuthExceptions[0].originalPath", "/old/*",
				"webAuthExceptions[0].method", "BASIC", "webAuthExceptions[0].basicUsername", "bob", "webAuthExceptions[0].basicPassword", "",
				"webAuthExceptions[2].path", "/api/*", "webAuthExceptions[2].method", "TOKEN",
				"webAuthExceptions[2].tokenHeaderName", "X-Key", "webAuthExceptions[2].tokenValue", "t",
				"webAuthExceptions[3].path", "/family/*", "webAuthExceptions[3].method", "SSO", "webAuthExceptions[3].loginPageId", "family1",
				"webAuthExceptions[3].groups", "g1", "webAuthExceptions[3].groups", "gone", "webAuthExceptions[3].groups", "g2",
				"webAuthExceptions[4].path", "", "webAuthExceptions[4].method", "SSO");

		assertEquals(WebAuthMethod.NONE, saved.web().authMethod());
		assertEquals(List.of(
				new AuthException("/new/*", WebAuthMethod.BASIC, "bob", "stored", null, null, List.of(), null, null, null),
				new AuthException("/api/*", WebAuthMethod.TOKEN, null, null, "X-Key", "encrypted t", List.of(), null, null, null),
				new AuthException("/family/*", WebAuthMethod.SSO, null, null, null, null, List.of("g1", "g2"), "family1", null, null)),
				saved.web().authExceptions());
	}

	@Test
	void anExceptionNeedsItsCredentials() throws Exception {
		var error = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> submit("/servers", "webAuth.method", "NONE",
				"webAuthExceptions[0].path", "/admin/*", "webAuthExceptions[0].originalPath", "/was/*", "webAuthExceptions[0].method", "BASIC"));
		String page = error.getMessage();
		assertTrue(page.contains("Enter a password for basic authentication for &quot;/admin/*&quot;."), page);
		assertTrue(page.matches("(?s).*originalPath\"\\s+value=\"/was/\\*\".*"), page);
	}

	private static final ProgramDto PHOTOS = new ProgramDto("p1", "photos", "WEBSITE", false, null, "hash", "stored-cipher", List.of(), List.of(), List.of("g1"), null, null);
	private static final ProgramDto WORKER = new ProgramDto("p2", "worker", "SERVICE", false, null, "hash", null, List.of(), List.of(), List.of(), null, null);

	private static Server oidcServer(WebAuthMethod method) {
		return new Server("a", "example.com", "home", "127.0.0.1", new WebConfig(Protocol.HTTP, 80, method,
				null, null, null, null, null, List.of("g1"), null, null, "p1"), null, null, null);
	}

	@Test
	void theOidcClientOfTheServerIsSelected() throws Exception {
		when(identityProviderClient.listUserGroups()).thenReturn(List.of(new UserGroupDto("g1", "Family", 1)));
		when(identityProviderClient.listPrograms()).thenReturn(List.of(PHOTOS, WORKER));
		when(serverStore.find(any())).thenReturn(oidcServer(WebAuthMethod.SSO));
		String page = page("/servers/a.example.com/edit");
		assertTrue(page.matches("(?s).*id=\"webAuth.oidcEnabled\"[^>]*checked.*"), page);
		assertTrue(page.matches("(?s).*<option value=\"p1\"\\s+selected=\"selected\">photos</option>.*"), page);
		assertTrue(page.contains(">worker<"), page);
		assertFalse(page.contains("stored-cipher"), page);
		assertTrue(page.contains("id=\"oidc-client-form\""), page);
		assertTrue(page.contains("name=\"softwareType\""), page);
		assertTrue(page.contains("name=\"webAuthExceptions[INDEX].oidcClientId\""), page);
		assertTrue(page.indexOf("webAuth.oidcEnabled") < page.indexOf("webAuth.loginPageId"), "OIDC comes first");
		write("rendered.oidc", page);
		assertFalse(page("/servers/new").matches("(?s).*id=\"webAuth.oidcEnabled\"[^>]*checked.*"));

		when(identityProviderClient.listPrograms()).thenThrow(new IllegalStateException("down"));
		assertFalse(page("/servers/a.example.com/edit").contains("oidc-client-form"));
	}

	@Test
	void theOidcClientIsSaved() throws Exception {
		when(identityProviderClient.listPrograms()).thenReturn(List.of(PHOTOS, WORKER));
		when(serverStore.find(any())).thenReturn(oidcServer(WebAuthMethod.SSO));
		String[] ticked = {"webOidcShown", "true", "webAuth.method", "SSO", "webAuth.oidcEnabled", "true", "webAuth.oidcClientId", "p1"};
		assertEquals("p1", submit("/servers/a.example.com", ticked).web().oidcClientId());
		assertEquals(null, submit("/servers/a.example.com", "webOidcShown", "true", "webAuth.method", "SSO", "webAuth.oidcClientId", "p1")
				.web().oidcClientId());
		assertEquals("p1", submit("/servers/a.example.com", "webAuth.method", "SSO").web().oidcClientId(), "the page couldn't show it");

		when(identityProviderClient.listPrograms()).thenThrow(new IllegalStateException("down"));
		assertEquals("p1", submit("/servers/a.example.com", ticked).web().oidcClientId());
	}

	@Test
	void anOidcServerNeedsAClient() throws Exception {
		when(identityProviderClient.listPrograms()).thenReturn(List.of(PHOTOS, WORKER));
		for (String client : List.of("", "gone")) {
			var error = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> submit("/servers", "webOidcShown", "true",
					"webAuth.method", "SSO", "webAuth.oidcEnabled", "true", "webAuth.oidcClientId", client));
			assertTrue(error.getMessage().contains("<li>Select an OIDC client.</li>"), error.getMessage());
			assertTrue(error.getMessage().matches("(?s).*id=\"webAuth.oidcEnabled\"[^>]*checked.*"), "still ticked");
			assertEquals(null, submit("/servers", "webOidcShown", "true", "webAuth.method", "NONE", "webAuth.oidcEnabled", "true",
					"webAuth.oidcClientId", client).web().oidcClientId());
		}
	}

	@Test
	void anExceptionHasItsOwnOidcClient() throws Exception {
		when(identityProviderClient.listPrograms()).thenReturn(List.of(PHOTOS, WORKER));
		String[] form = {"webOidcShown", "true", "webAuth.method", "SSO", "webAuthExceptions[0].path", "/photos/*",
				"webAuthExceptions[0].method", "SSO", "webAuthExceptions[0].oidcEnabled", "true", "webAuthExceptions[0].oidcClientId", "p1"};
		Server saved = submit("/servers", form);
		assertEquals(null, saved.web().oidcClientId());
		assertEquals("p1", saved.web().authExceptions().getFirst().oidcClientId());

		when(serverStore.find(any())).thenReturn(saved);
		String page = page("/servers/a.example.com/edit");
		assertTrue(page.matches("(?s).*id=\"webAuthExceptions\\[0]\\.oidcEnabled\"[^>]*checked.*"), page);
		assertFalse(page.matches("(?s).*id=\"webAuth\\.oidcEnabled\"[^>]*checked.*"), page);

		form[form.length - 1] = "gone";
		var error = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> submit("/servers", form));
		assertTrue(error.getMessage().contains("Select an OIDC client for &quot;/photos/*&quot;."), error.getMessage());
	}
}
