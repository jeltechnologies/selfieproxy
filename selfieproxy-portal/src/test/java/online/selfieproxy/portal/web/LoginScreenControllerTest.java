package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import online.selfieproxy.portal.domain.LoginScreenSettings;
import online.selfieproxy.portal.domain.LoginScreenSettingsStore;

class LoginScreenControllerTest {

	@TempDir
	private Path tempDir;

	/** The page stays the same after OK, so without the message a save looks as if it did nothing. */
	@Test
	void savingStoresTheSettingsAndSaysSo() throws Exception {
		LoginScreenSettingsStore store = new LoginScreenSettingsStore(tempDir.resolve("settings.json").toString());
		MockMvc mockMvc = MockMvcBuilders
				.standaloneSetup(new LoginScreenController(store, null, tempDir.toString())).build();

		mockMvc.perform(post("/login-screen").param("logoEnabled", "true").param("slogan", "My slogan"))
				.andExpect(redirectedUrl("/login-screen")).andExpect(flash().attribute("saved", true));
		assertEquals("My slogan", store.load().slogan());

		mockMvc.perform(post("/login-screen").param("slogan", " "));
		assertEquals("", store.load().slogan());

		mockMvc.perform(post("/login-screen/defaults"))
				.andExpect(redirectedUrl("/login-screen")).andExpect(flash().attribute("saved", true));
		assertEquals(LoginScreenSettings.defaults(), store.load());
	}
}
