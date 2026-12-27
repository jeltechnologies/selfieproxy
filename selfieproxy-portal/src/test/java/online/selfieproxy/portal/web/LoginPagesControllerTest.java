package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.RedirectView;

import online.selfieproxy.portal.domain.AuthException;
import online.selfieproxy.portal.domain.LoginPage;
import online.selfieproxy.portal.domain.LoginPageImageStore;
import online.selfieproxy.portal.domain.LoginPageStore;
import online.selfieproxy.portal.domain.Protocol;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.domain.WebAuthMethod;
import online.selfieproxy.portal.domain.WebConfig;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.ProgramDto;

class LoginPagesControllerTest {

	@TempDir
	Path dir;

	private LoginPageStore store;
	private ServerStore servers;
	private final IdentityProviderClient identityProvider = org.mockito.Mockito.mock(IdentityProviderClient.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		store = new LoginPageStore(dir.resolve("login-pages.json").toString());
		servers = new ServerStore(dir.resolve("servers.json").toString());
		mockMvc = MockMvcBuilders
				.standaloneSetup(new LoginPagesController(store, new LoginPageImageStore(dir.resolve("images").toString()), servers, identityProvider))
				.setViewResolvers((view, locale) -> view.startsWith("redirect:") ? new RedirectView(view.substring("redirect:".length()))
						: (m, request, response) -> {
						}).build();
	}

	private void server(String subdomain, WebAuthMethod method, String loginPageId) {
		servers.save(new Server(subdomain, "example.com", "home", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 80, method, null, null, null, null, null, null, loginPageId, null, null), null, null, null));
	}

	private LoginPage add(String name) throws Exception {
		mockMvc.perform(multipart("/login-pages/new").param("name", name).param("logoEnabled", "true"))
				.andExpect(redirectedUrl("/login-pages"));
		return store.findByName(name.trim());
	}

	private static MockMultipartFile png(String field, String content) {
		return new MockMultipartFile(field, "x.png", "image/png", content.getBytes());
	}

	private Path image(String filename) {
		return dir.resolve("images").resolve(filename);
	}

	@Test
	void theListStartsWithDefaultAndCountsServersThatUseTheLogin() throws Exception {
		LoginPage page = add("Family");
		server("a", WebAuthMethod.SSO, page.id());
		server("b", WebAuthMethod.SSO, null);
		server("c", WebAuthMethod.SSO, "gone");
		server("d", WebAuthMethod.NONE, page.id());
		servers.save(new Server("e", "example.com", "home", "127.0.0.1", new WebConfig(Protocol.HTTP, 80, WebAuthMethod.NONE,
				null, null, null, null, List.of(
						new AuthException("/x", WebAuthMethod.SSO, null, null, null, null, null, page.id(), null, null),
						new AuthException("/y", WebAuthMethod.SSO, null, null, null, null, null, page.id(), null, null))), null, null, null));
		// With an OIDC client, that of the client counts.
		servers.save(new Server("f", "example.com", "home", "127.0.0.1", new WebConfig(Protocol.HTTP, 80, WebAuthMethod.SSO,
				null, null, null, null, null, null, null, null, "p1"), null, null, null));
		org.mockito.Mockito.when(identityProvider.listPrograms()).thenReturn(List.of(new ProgramDto("p1", "photos", "WEBSITE", false, null,
				null, null, null, null, null, page.id(), null)));
		mockMvc.perform(get("/login-pages")).andExpect(model().attribute("loginPages", List.of(
				new LoginPagesController.LoginPageRow(null, "Default", 2),
				new LoginPagesController.LoginPageRow(page.id(), "Family", 3))));
	}

	private void refused(String name, String... errors) throws Exception {
		mockMvc.perform(multipart("/login-pages/new").param("name", name))
				.andExpect(model().attribute("errors", List.of(errors)));
	}

	@Test
	void namesAreRequiredAndUnique() throws Exception {
		LoginPage page = add("Family");
		refused(" ", "Enter a name for the login page.");
		refused("family", "There already is a login page named \"family\".");
		refused("DEFAULT", "There already is a login page named \"DEFAULT\".");
		assertEquals(List.of(page), store.list());
		mockMvc.perform(multipart("/login-pages/" + page.id() + "/edit").param("name", "FAMILY")).andExpect(redirectedUrl("/login-pages"));
		assertEquals("FAMILY", store.find(page.id()).name());
		mockMvc.perform(get("/login-pages/unknown/edit")).andExpect(status().isNotFound());
	}

	@Test
	void imagesAreReplacedAndRemovedOnlyWhenTheRestIsSavedToo() throws Exception {
		mockMvc.perform(multipart("/login-pages/new").file(png("backgroundLight", "one")).param("name", "Family"))
				.andExpect(redirectedUrl("/login-pages"));
		LoginPage page = store.findByName("Family");
		String url = "/login-pages/" + page.id();
		assertEquals(page.id() + "-light.png", page.backgroundLightFilename());
		assertNull(page.backgroundDarkFilename());
		mockMvc.perform(get(url + "/background/light")).andExpect(content().string("one"));
		mockMvc.perform(get(url + "/background/dark")).andExpect(status().isNotFound());

		mockMvc.perform(multipart(url + "/edit").file(png("backgroundLight", "two")).param("name", ""))
				.andExpect(model().attribute("errors",
						List.of("Enter a name for the login page.", "Nothing was saved. Choose the background image again.")));
		mockMvc.perform(multipart(url + "/edit").file(new MockMultipartFile("backgroundDark", "x.svg", "image/svg+xml", "x".getBytes()))
				.param("name", "Family")).andExpect(model().attributeExists("errors"));
		assertEquals("one", Files.readString(image(page.backgroundLightFilename())));

		mockMvc.perform(multipart(url + "/edit").file(new MockMultipartFile("backgroundLight", "x.gif", "image/gif", "three".getBytes()))
				.file(new MockMultipartFile("backgroundDark", "", "application/octet-stream", new byte[0]))
				.param("name", "Family")).andExpect(redirectedUrl("/login-pages"));
		assertFalse(Files.exists(image(page.id() + "-light.png")));
		assertEquals("three", Files.readString(image(page.id() + "-light.gif")));

		mockMvc.perform(multipart(url + "/edit").param("name", "Family").param("removeBackgroundLight", "true"));
		assertNull(store.find(page.id()).backgroundLightFilename());
		assertFalse(Files.exists(image(page.id() + "-light.gif")));
	}

	@Test
	void serversGetTheDefaultLoginPageWhenTheirsIsRemoved() throws Exception {
		LoginPage page = add("Family");
		LoginPage other = add("Work");
		server("a", WebAuthMethod.SSO, page.id());
		server("b", WebAuthMethod.SSO, other.id());
		mockMvc.perform(post("/login-pages/" + page.id() + "/delete")).andExpect(redirectedUrl("/login-pages"));
		assertEquals(List.of(other), store.list());
		assertNull(servers.find("a.example.com").web().loginPageId());
		assertEquals(other.id(), servers.find("b.example.com").web().loginPageId());
	}

	@Test
	void anUnreadableFileIsNotOverwritten() throws Exception {
		Files.writeString(dir.resolve("login-pages.json"), "[{\"id");
		assertThrows(IllegalStateException.class, () -> store.save(new LoginPage("a", "A", true, true, null, null)));
		assertEquals("[{\"id", Files.readString(dir.resolve("login-pages.json")));
	}
}
