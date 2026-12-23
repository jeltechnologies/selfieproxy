package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.RedirectView;

import online.selfieproxy.portal.domain.BuiltInLanguages;
import online.selfieproxy.portal.domain.LoginLanguageStore;
import online.selfieproxy.portal.domain.LoginLanguageText;
import online.selfieproxy.portal.domain.LoginLanguages;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.LoginLanguageDto;

class LanguagesControllerTest {

	@TempDir
	Path dir;

	private static final List<LoginLanguageDto> BUILT_IN = List.of(new LoginLanguageDto("English", List.of("en", "en-GB")));

	private final IdentityProviderClient client = mock(IdentityProviderClient.class);
	private LoginLanguageStore store;
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		when(client.listLoginLanguages()).thenReturn(BUILT_IN);
		BuiltInLanguages builtInLanguages = new BuiltInLanguages(client);
		store = new LoginLanguageStore(dir.resolve("login-languages.json").toString(), builtInLanguages);
		mockMvc = MockMvcBuilders.standaloneSetup(new LanguagesController(store, builtInLanguages))
				.setViewResolvers((view, locale) -> view.startsWith("redirect:") ? new RedirectView(view.substring("redirect:".length()))
						: (m, request, response) -> {
						}).build();
	}

	/** Every text is its field's name plus suffix, except welcome. */
	private static MockHttpServletRequestBuilder texts(MockHttpServletRequestBuilder request, String welcome, String suffix) {
		LoginLanguageText.fields().forEach(field ->
				request.param(field.name(), field.name().equals("welcome") ? welcome : field.name() + suffix));
		return request;
	}

	private void add(String code, String welcome) throws Exception {
		mockMvc.perform(texts(post("/languages/new").param("code", code), welcome, "")).andExpect(redirectedUrl("/languages"));
	}

	@Test
	void languagesCanBeAddedChangedAndRemoved() throws Exception {
		add("nl", " Welkom bij ");
		add("af", "Welkom by");
		mockMvc.perform(get("/languages"))
				.andExpect(model().attribute("languages", List.of(new LanguagesController.LanguageRow("af", "Afrikaans"),
						new LanguagesController.LanguageRow("nl", "Dutch - Nederlands"))))
				.andExpect(model().attribute("builtIn", BUILT_IN));
		assertEquals("Welkom bij", store.find("nl").welcome());
		assertEquals("protectedBy", store.find("nl").protectedBy());
		mockMvc.perform(texts(post("/languages/nl/edit"), "Hallo bij", "")).andExpect(redirectedUrl("/languages"));
		assertEquals("Hallo bij", store.find("nl").welcome());
		mockMvc.perform(post("/languages/nl/delete")).andExpect(redirectedUrl("/languages"));
		assertEquals(List.of("af"), List.copyOf(store.list().keySet()));
		verify(client, times(1)).listLoginLanguages();
	}

	@Test
	void aLanguageOfSelfieProxyItselfCannotBeChanged() throws Exception {
		mockMvc.perform(texts(post("/languages/new").param("code", "en-GB"), "x", ""))
				.andExpect(model().attribute("errors", List.of("English (United Kingdom) is already in the list.")));
		mockMvc.perform(get("/languages/en/edit")).andExpect(status().isNotFound());
		mockMvc.perform(texts(post("/languages/en/edit"), "x", "")).andExpect(status().isNotFound());
		mockMvc.perform(post("/languages/en/delete")).andExpect(status().isNotFound());
		assertThrows(IllegalArgumentException.class, () -> store.save("en", LoginLanguageText.ENGLISH));

		Files.writeString(dir.resolve("login-languages.json"), "{\"en\": {\"welcome\": \"Hi\"}, \"nl\": {\"welcome\": \"Hallo\"}}");
		assertEquals(List.of("nl"), List.copyOf(store.list().keySet()));
	}

	@Test
	void everyTextIsRequiredAndLimited() throws Exception {
		mockMvc.perform(post("/languages/new").param("code", "nl"))
				.andExpect(model().attribute("errors", LoginLanguageText.fields().stream()
						.map(field -> "Enter a text for \"" + field.label() + "\".").toList()));
		mockMvc.perform(texts(post("/languages/new"), "Welkom bij", ""))
				.andExpect(model().attribute("errors", List.of("Choose a language.")));
		mockMvc.perform(texts(post("/languages/new").param("code", "tlh"), "x", ""))
				.andExpect(model().attribute("errors", List.of("Choose a language.")));
		mockMvc.perform(texts(post("/languages/new").param("code", "nl"), "a".repeat(51), ""))
				.andExpect(model().attribute("code", "nl"))
				.andExpect(model().attribute("errors", List.of("\"Welcome to\" can be at most 50 characters.")));
		assertFalse(Files.exists(dir.resolve("login-languages.json")));
		add("nl", "Welkom bij");
		mockMvc.perform(texts(post("/languages/nl/edit"), " ", ""))
				.andExpect(model().attribute("errors", List.of("Enter a text for \"Welcome to\".")));
		assertEquals("Welkom bij", store.find("nl").welcome());
	}

	@Test
	void unknownLanguagesCannotBeEdited() throws Exception {
		mockMvc.perform(get("/languages/nl/edit")).andExpect(status().isNotFound());
		mockMvc.perform(texts(post("/languages/nl/edit"), "x", "")).andExpect(status().isNotFound());
		mockMvc.perform(post("/languages/nl/delete")).andExpect(status().isNotFound());
	}

	@Test
	void anUnreadableFileIsNotOverwritten() throws Exception {
		Files.writeString(dir.resolve("login-languages.json"), "{\"nl");
		assertThrows(IllegalStateException.class, () -> store.save("nl", LoginLanguageText.ENGLISH));
		assertEquals("{\"nl", Files.readString(dir.resolve("login-languages.json")));
	}

	@Test
	void theLanguagesAreThoseOfChrome() {
		assertEquals(183, LoginLanguages.all().size());
		assertEquals("Dutch - Nederlands", LoginLanguages.label("nl"));
		assertEquals(Map.of(), store.list());
	}
}
