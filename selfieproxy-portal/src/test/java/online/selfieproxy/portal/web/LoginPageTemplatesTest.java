package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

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
import online.selfieproxy.portal.domain.LoginLanguageStore;
import online.selfieproxy.portal.domain.LoginLanguageText;
import online.selfieproxy.portal.domain.LoginPage;
import online.selfieproxy.portal.domain.LoginPageImageStore;
import online.selfieproxy.portal.domain.LoginPageStore;
import online.selfieproxy.portal.domain.Protocol;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.domain.TunnelMapper;
import online.selfieproxy.portal.domain.TunnelRepairService;
import online.selfieproxy.portal.domain.WebAuthMethod;
import online.selfieproxy.portal.domain.WebConfig;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.LoginLanguageDto;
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
				null, null, null, null, null, null, "family1", "A & B"), null, null, null);
		when(serverStore.find(any())).thenReturn(server);
		String page = page("/servers/a.example.com/edit");
		assertTrue(page.contains("<option value=\"\">Default</option>"), page);
		assertTrue(page.matches("(?s).*<option value=\"family1\"\\s+selected=\"selected\">The &quot;family&quot;</option>.*"), page);
		assertTrue(page.contains("value=\"A &amp; B\""), page);
		assertFalse(page("/servers/new").contains("value=\"family1\" selected"));
	}
}
