package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.RedirectView;

import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.config.OidcProperties;
import online.selfieproxy.portal.domain.Protocol;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.domain.WebAuthMethod;
import online.selfieproxy.portal.domain.WebConfig;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserSummaryDto;

class UserGroupsControllerTest {

	private final IdentityProviderClient identityProvider = mock(IdentityProviderClient.class);
	private final BoringProxyClient boringProxy = mock(BoringProxyClient.class);

	@TempDir
	private Path dir;
	private ServerStore servers;

	private MockMvc mockMvc(String issuer) {
		return MockMvcBuilders.standaloneSetup(
				new UserGroupsController(identityProvider, boringProxy, servers, new OidcProperties(issuer)))
				.setViewResolvers((view, locale) -> view.startsWith("redirect:")
						? new RedirectView(view.substring("redirect:".length()))
						: (m, request, response) -> {
						}).build();
	}

	private void server(String subdomain, WebAuthMethod method, String... groups) {
		servers.save(new Server(subdomain, "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 80, method, null, null, null, null, List.of("/x"), List.of(groups)), null, null, null));
	}

	@BeforeEach
	void setUp() {
		servers = new ServerStore(dir.resolve("servers.json").toString());
		server("a", WebAuthMethod.SSO, "g1", "g2");
		server("b", WebAuthMethod.SSO);
		server("c", WebAuthMethod.TOKEN, "g1");
		when(identityProvider.listUserGroups()).thenReturn(List.of(new UserGroupDto("g1", "Family", 1)));
		when(identityProvider.listUsers()).thenReturn(List.of(
				new UserSummaryDto("admin", true, false, null, null, false, null, null, null, null, null),
				new UserSummaryDto("alice", false, false, null, null, false, "Alice", "Jansen", null, Map.of(), List.of("g1")),
				new UserSummaryDto("bob", false, false, null, null, false, null, null, null, Map.of(), List.of("g2"))));
	}

	@Test
	void theListCountsOnlyServersThatUseTheLogin() throws Exception {
		mockMvc("").perform(get("/user-groups"))
				.andExpect(model().attribute("groups", List.of(new UserGroupsController.GroupRow("g1", "Family", 1, 1))));
	}

	@Test
	void removingAGroupTakesItOffServersAndEndsOnlyItsUsersSessions() throws Exception {
		mockMvc("").perform(post("/user-groups/g1/delete")).andExpect(redirectedUrl("/user-groups"));
		verify(identityProvider).deleteUserGroup("g1");
		verify(boringProxy).endSsoSessions("alice");
		verify(boringProxy, never()).endSsoSessions("bob");
		ServerStore reread = new ServerStore(dir.resolve("servers.json").toString());
		assertEquals(List.of("g2"), reread.find("a.example.com").web().groups());
		assertEquals(List.of(), reread.find("c.example.com").web().groups());
		assertEquals(List.of("/x"), reread.find("a.example.com").web().authExemptPaths());
	}

	private static List<UserGroupsController.UserOption> options(boolean alice, boolean bob) {
		return List.of(new UserGroupsController.UserOption("alice", "alice (Alice Jansen)", alice),
				new UserGroupsController.UserOption("bob", "bob", bob));
	}

	@Test
	void usersAreChosenOnTheGroupsOwnPage() throws Exception {
		mockMvc("").perform(get("/user-groups/new")).andExpect(model().attribute("users", options(false, false)));
		mockMvc("").perform(get("/user-groups/g1/edit")).andExpect(model().attribute("users", options(true, false)));

		when(identityProvider.addUserGroup("Work")).thenReturn(new UserGroupResultDto("g3", null));
		when(identityProvider.setUserGroupMembers("g3", List.of("alice", "bob"))).thenReturn(List.of("alice", "bob"));
		mockMvc("").perform(post("/user-groups/new").param("name", "Work").param("users", "alice", "bob"))
				.andExpect(redirectedUrl("/user-groups"));
		verify(boringProxy).endSsoSessions("bob");

		when(identityProvider.renameUserGroup("g1", "Family")).thenReturn(new UserGroupResultDto("g1", null));
		mockMvc("").perform(post("/user-groups/g1/edit").param("name", "Family")).andExpect(redirectedUrl("/user-groups"));
		verify(identityProvider).setUserGroupMembers("g1", List.of());
	}

	@Test
	void aRefusedNameIsShown() throws Exception {
		when(identityProvider.renameUserGroup(any(), any())).thenReturn(new UserGroupResultDto(null, "That name is already in use."));
		mockMvc("").perform(post("/user-groups/g1/edit").param("name", "Administrators").param("users", "bob"))
				.andExpect(model().attribute("users", options(false, true)))
				.andExpect(model().attribute("originalName", "Family"))
				.andExpect(model().attribute("name", "Administrators"))
				.andExpect(model().attribute("error", "That name is already in use."));
		mockMvc("").perform(get("/user-groups/Administrators/edit")).andExpect(status().isNotFound());
	}

	@Test
	void nothingWorksWithAnExternalIdentityProvider() throws Exception {
		MockMvc external = mockMvc("https://idp.example.com");
		for (String path : List.of("/user-groups", "/user-groups/new", "/user-groups/g1/edit")) {
			external.perform(get(path)).andExpect(status().isNotFound());
		}
		for (String path : List.of("/user-groups/new", "/user-groups/g1/edit", "/user-groups/g1/delete")) {
			external.perform(post(path).param("name", "x")).andExpect(status().isNotFound());
		}
		verifyNoInteractions(identityProvider);
	}
}
