package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import online.selfieproxy.portal.boringproxy.CertRenewalStatusService;
import online.selfieproxy.portal.config.BoringProxyProperties;
import online.selfieproxy.portal.domain.LoginPage;
import online.selfieproxy.portal.domain.LoginPageStore;
import online.selfieproxy.portal.domain.Protocol;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.domain.WebAuthMethod;
import online.selfieproxy.portal.domain.WebConfig;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.ProgramDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
import online.selfieproxy.portal.security.NetworkServiceCredentialCipher;

@WebMvcTest(ProgramsController.class)
class ProgramsControllerTest {

	@Autowired
	private MockMvc mockMvc;
	@MockitoBean
	private IdentityProviderClient identityProvider;
	@MockitoBean
	private NetworkServiceCredentialCipher cipher;
	@MockitoBean
	private BoringProxyProperties properties;
	@MockitoBean
	private LoginPageStore loginPageStore;
	@MockitoBean(name = "certRenewalStatusService")
	private CertRenewalStatusService certRenewalStatusService;
	@MockitoBean
	private ServerStore serverStore;

	@BeforeEach
	void setUp() {
		when(properties.authSubdomain()).thenReturn("auth");
		when(properties.primaryDomain()).thenReturn("example.com");
		when(cipher.encrypt("a-new-client-secret")).thenReturn("encrypted-new");
		when(cipher.decrypt("encrypted")).thenReturn("the-client-secret");
		when(identityProvider.listUserGroups()).thenReturn(List.of(new UserGroupDto("g1", "Family", 1), new UserGroupDto("g2", "Work", 1)));
		when(identityProvider.listPrograms()).thenReturn(List.of(
				new ProgramDto("p1", "photos-id", "WEBSITE", true, null, "the-hash", "encrypted",
						List.of("https://a.example.com/cb", "https://*.example.com/*"), List.of(), List.of("g1"), null, null),
				new ProgramDto("p2", "worker-id", "SERVICE", false, null, "other-hash", null, List.of(), List.of(), List.of(), null, null)));
	}

	private static MockHttpServletRequestBuilder get(String path) {
		return request(HttpMethod.GET, path).header("X-Selfieproxy-Sso-Verified", "true");
	}

	private static MockHttpServletRequestBuilder post(String path) {
		return request(HttpMethod.POST, path).header("X-Selfieproxy-Sso-Verified", "true");
	}

	private String page(String path) throws Exception {
		return mockMvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	@Test
	void thePagesNeverContainTheSecret() throws Exception {
		String list = page("/oidc-clients");
		assertTrue(list.contains(">Authorization code with client secret, and client credentials<") && list.contains("worker-id") && list.contains(">Client credentials<"));
		String edit = page("/oidc-clients/p1/edit");
		for (String page : List.of(list, edit)) {
			for (String secret : List.of("the-client-secret", "the-hash", "\"encrypted\"")) {
				assertFalse(page.contains(secret), secret);
			}
		}
		for (String path : List.of("", "/.well-known/openid-configuration", "/authorize", "/token", "/userinfo", "/jwks.json", "/logout")) {
			assertTrue(edit.contains("value=\"https://auth.example.com" + path + "\""), path);
		}
		assertTrue(edit.contains("value=\"https://a.example.com/cb\"") && edit.contains("value=\"https://*.example.com/*\""), edit);
		assertEquals(3, edit.split("name=\"redirectUris\"").length);
		assertEquals(2, edit.split("id=\"redirectUris\"").length);
		assertTrue(edit.contains("data-mandatory=\"false\""), edit);
		String add = page("/oidc-clients/new");
		assertEquals(3, add.split("name=\"redirectUris\"").length);
		assertTrue(add.contains("value=\"https://*.example.com/*\"") && add.contains("value=\"https://example.com/*\""), add);
		assertTrue(add.contains(">Authorization code with client secret. Most common for server-side web applications<"), add);
		assertTrue(add.matches("(?s).*value=\"SERVER\" checked.*"), add);
		assertTrue(add.contains("data-mandatory=\"true\""), add);
		assertTrue(edit.contains("data-url=\"/oidc-clients/p1/secret\""));
		assertTrue(edit.matches("(?s).*value=\"g1\" checked.*") && !edit.matches("(?s).*value=\"g2\" checked.*"), edit);
		assertTrue(edit.matches("(?s).*value=\"SERVER_AND_SERVICE\" checked.*"), edit);
		assertTrue(page("/oidc-clients/p2/edit").matches("(?s).*value=\"SERVICE\" checked.*"));
		assertFalse(page("/oidc-clients/p2/edit").contains("data-url"));
		assertFalse(page("/oidc-clients/new").contains("delete-form"));
		mockMvc.perform(get("/oidc-clients/gone/edit")).andExpect(status().isNotFound());
	}

	@Test
	void theSecretIsOnlySentWhenAskedForAndNeverCached() throws Exception {
		mockMvc.perform(get("/oidc-clients/p1/secret")).andExpect(content().string("the-client-secret"))
				.andExpect(header().string("Cache-Control", "no-store"));
		mockMvc.perform(get("/oidc-clients/p2/secret")).andExpect(status().isNotFound());
	}

	@Test
	void anEmptySecretKeepsTheCurrentOne() throws Exception {
		when(identityProvider.changeProgram(eq("p1"), any())).thenReturn(new ProgramResultDto("p1", null));
		for (String secret : new String[] { "", " a-new-client-secret " }) {
			mockMvc.perform(post("/oidc-clients/p1/edit").param("softwareType", "SERVER").param("clientId", "new-id")
					.param("secret", secret).param("redirectUris", "https://a.example.com/cb", "", " *.example.com ").param("groups", "g1", "g2"))
					.andExpect(redirectedUrl("/oidc-clients"));
		}
		ArgumentCaptor<ProgramDto> sent = ArgumentCaptor.forClass(ProgramDto.class);
		verify(identityProvider, org.mockito.Mockito.times(2)).changeProgram(eq("p1"), sent.capture());
		List<String> addresses = List.of("https://a.example.com/cb", "*.example.com");
		assertEquals(List.of(
				new ProgramDto(null, "new-id", "WEBSITE", false, null, null, null, addresses, List.of(), List.of("g1", "g2"), null, null),
				new ProgramDto(null, "new-id", "WEBSITE", false, "a-new-client-secret", null, "encrypted-new", addresses, List.of(),
						List.of("g1", "g2"), null, null)), sent.getAllValues());
	}

	@Test
	void theLoginPageIsSavedAndShown() throws Exception {
		LoginPage family = new LoginPage("family1", "Family", true, true, null, null);
		when(loginPageStore.list()).thenReturn(List.of(family));
		when(loginPageStore.find("family1")).thenReturn(family);
		when(identityProvider.addProgram(any())).thenReturn(new ProgramResultDto("new", null));
		for (String id : List.of("family1", "gone")) {
			mockMvc.perform(post("/oidc-clients/new").param("clientId", "x").param("loginPageId", id).param("loginPageName", "Photos"));
		}
		ArgumentCaptor<ProgramDto> sent = ArgumentCaptor.forClass(ProgramDto.class);
		verify(identityProvider, org.mockito.Mockito.times(2)).addProgram(sent.capture());
		assertEquals("family1 Photos", sent.getAllValues().getFirst().loginPageId() + " " + sent.getAllValues().getFirst().loginPageName());
		assertEquals(null, sent.getAllValues().getLast().loginPageId());

		when(identityProvider.listPrograms()).thenReturn(List.of(new ProgramDto("p3", "x", "WEBSITE", false, null, "hash", null, List.of(),
				List.of(), List.of(), "family1", "Photos")));
		String edit = page("/oidc-clients/p3/edit");
		assertTrue(edit.matches("(?s).*value=\"family1\" selected=\"selected\">Family<.*") && edit.contains("value=\"Photos\""), edit);
	}

	@Test
	void anErrorIsShownWithWhatWasEntered() throws Exception {
		when(identityProvider.addProgram(any())).thenReturn(new ProgramResultDto(null, "That client ID is already in use."));
		String page = mockMvc.perform(post("/oidc-clients/new").param("softwareType", "BROWSER").param("clientId", "typed-id")
				.param("groups", "g2")).andReturn().getResponse().getContentAsString();
		assertTrue(page.contains("That client ID is already in use.") && page.contains("typed-id"));
		assertTrue(page.contains("value=\"BROWSER\" checked"));
		assertTrue(page.matches("(?s).*value=\"g2\" checked.*"));
	}

	@Test
	void aProgramCanBeRemoved() throws Exception {
		mockMvc.perform(post("/oidc-clients/p1/delete")).andExpect(redirectedUrl("/oidc-clients"));
		verify(identityProvider).deleteProgram("p1");
	}

	@Test
	void eachTypeOfSoftwareIsStoredAndShownAgain() throws Exception {
		when(identityProvider.addProgram(any())).thenReturn(new ProgramResultDto("new", null));
		String[][] choices = {{"SERVER", "WEBSITE", "false"}, {"BROWSER", "BROWSER", "false"}, {"SERVICE", "SERVICE", "false"},
				{"SERVER_AND_SERVICE", "WEBSITE", "true"}};
		for (String[] choice : choices) {
			mockMvc.perform(post("/oidc-clients/new").param("softwareType", choice[0]).param("clientId", "x"))
					.andExpect(redirectedUrl("/oidc-clients"));
		}
		ArgumentCaptor<ProgramDto> sent = ArgumentCaptor.forClass(ProgramDto.class);
		verify(identityProvider, org.mockito.Mockito.times(4)).addProgram(sent.capture());
		for (int i = 0; i < choices.length; i++) {
			assertEquals(choices[i][1] + choices[i][2], sent.getAllValues().get(i).type() + sent.getAllValues().get(i).serviceLogin());
			assertEquals(choices[i][0], ProgramsController.SoftwareType.of(sent.getAllValues().get(i)).name());
		}
	}

	@Test
	void theDialogAnswersInJson() throws Exception {
		when(identityProvider.addProgram(any())).thenReturn(new ProgramResultDto("new", null), new ProgramResultDto(null, "No."));
		mockMvc.perform(post("/oidc-clients/dialog").param("softwareType", "SERVICE").param("clientId", "x"))
				.andExpect(content().json("{\"id\":\"new\"}"));
		mockMvc.perform(post("/oidc-clients/dialog")).andExpect(content().json("{\"error\":\"No.\"}"));
		ArgumentCaptor<ProgramDto> sent = ArgumentCaptor.forClass(ProgramDto.class);
		verify(identityProvider, org.mockito.Mockito.times(2)).addProgram(sent.capture());
		assertEquals("SERVICE", sent.getAllValues().getFirst().type());
	}

	@Test
	void aClientUsedByAnExceptionCanNotBeRemoved() throws Exception {
		when(serverStore.values()).thenReturn(List.of(new Server("photos", "example.com", "home", "127.0.0.1", new WebConfig(Protocol.HTTP, 80,
				WebAuthMethod.NONE, null, null, null, null, List.of(new online.selfieproxy.portal.domain.AuthException("/x", WebAuthMethod.SSO,
						null, null, null, null, null, null, null, "p1"))), null, null, null)));
		mockMvc.perform(post("/oidc-clients/p1/delete")).andExpect(content().string(org.hamcrest.Matchers.containsString("photos.example.com uses")));
		verify(identityProvider, org.mockito.Mockito.never()).deleteProgram(any());
	}

	@Test
	void aClientUsedByAServerCanNotBeRemoved() throws Exception {
		when(serverStore.values()).thenReturn(List.of(new Server("photos", "example.com", "home", "127.0.0.1", new WebConfig(Protocol.HTTP, 80,
				WebAuthMethod.SSO, null, null, null, null, null, null, null, null, "p1"), null, null, null)));
		mockMvc.perform(post("/oidc-clients/p1/delete")).andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("photos.example.com uses")));
		verify(identityProvider, org.mockito.Mockito.never()).deleteProgram(any());
	}
}
