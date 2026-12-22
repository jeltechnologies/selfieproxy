package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.CreateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.UpdateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.UserResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserSummaryDto;

class UsersControllerTest {

	private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");

	private static String session(boolean disabled, Duration left, boolean rememberMe) {
		Instant endsAt = left == null ? null : NOW.plus(left);
		return UsersController.sessionText(new UserSummaryDto("alice", false, disabled, null, endsAt, rememberMe,
				null, null, null, null, null), NOW);
	}

	private final IdentityProviderClient identityProvider = mock(IdentityProviderClient.class);
	private final BoringProxyClient boringProxy = mock(BoringProxyClient.class);
	private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new UsersController(identityProvider, boringProxy)).build();

	private static UserSummaryDto user(String username, boolean admin) {
		return new UserSummaryDto(username, admin, false, null, null, false, null, null, admin ? null : "alice@example.com",
				admin ? null : Map.of("nr", 5), admin ? null : List.of("g1"));
	}

	@Test
	void attributesArriveAsTypedAndTheProfileIsSent() throws Exception {
		when(identityProvider.createUser(any())).thenReturn(new UserResultDto(true, List.of()));
		mockMvc.perform(post("/users/new").param("username", "").param("password", "p").param("confirmPassword", "p")
				.param("firstName", "Alice").param("email", "alice@example.com")
				.param("attributeName", "list").param("attributeValue", "a,b")
				.param("groups", "g1", "g2")).andExpect(redirectedUrl("/users"));
		verify(identityProvider).createUser(new CreateUserRequestDto("", "p", "p", "Alice", "", "alice@example.com", Map.of("list", "a,b"), List.of("g1", "g2")));
	}

	@Test
	void onlyARenameEndsSessionsAndDeletedAttributesAreGone() throws Exception {
		when(identityProvider.findUser("alice@example.com")).thenReturn(Optional.of(user("alice@example.com", false)));
		when(identityProvider.updateUser(any(), any())).thenReturn(new UserResultDto(true, List.of()));
		var edit = post("/users/{u}/edit", "alice@example.com").param("enabled", "true").param("email", "alice@example.com");
		mockMvc.perform(edit.param("username", "").param("groups", "g1")).andExpect(redirectedUrl("/users"));
		verify(boringProxy, never()).endSsoSessions(any());
		verify(identityProvider).updateUser("alice@example.com",
				new UpdateUserRequestDto("", "", "", "", false, "", "", "alice@example.com", Map.of(), List.of("g1")));

		mockMvc.perform(post("/users/{u}/edit", "alice@example.com").param("enabled", "true").param("username", "alice").param("groups", "g1"));
		verify(boringProxy).endSsoSessions("alice@example.com");
	}

	@Test
	void changedGroupsApplyAtOnce() throws Exception {
		when(identityProvider.findUser("alice")).thenReturn(Optional.of(user("alice", false)));
		when(identityProvider.updateUser(any(), any())).thenReturn(new UserResultDto(true, List.of()));
		mockMvc.perform(post("/users/alice/edit").param("enabled", "true").param("username", "alice"));
		verify(boringProxy).endSsoSessions("alice");
		verify(identityProvider).updateUser("alice", new UpdateUserRequestDto("alice", "", "", "", false, "", "", "", Map.of(), List.of()));
	}

	@Test
	void aRefusedSaveKeepsTheFormOnTheSameUserWithWhatWasTyped() throws Exception {
		when(identityProvider.findUser("alice")).thenReturn(Optional.of(user("alice", false)));
		when(identityProvider.updateUser(any(), any())).thenReturn(new UserResultDto(false, List.of("That username is already in use.")));
		mockMvc.perform(post("/users/alice/edit").param("username", "bob").param("email", "x@example.com").param("groups", "g2")
				.param("attributeName", "nr", "code").param("attributeValue", "6", "007"))
				.andExpect(model().attribute("originalUsername", "alice"))
				.andExpect(model().attribute("username", "bob"))
				.andExpect(model().attribute("selectedGroups", List.of("g2")))
				.andExpect(model().attribute("email", "x@example.com"))
				.andExpect(model().attribute("attributes", List.of(new UsersController.AttributeRow("nr", "6"),
						new UsersController.AttributeRow("code", "007"))));
	}

	@Test
	void noProfileIsSentForTheAdmin() throws Exception {
		when(identityProvider.findUser("admin")).thenReturn(Optional.of(user("admin", true)));
		when(identityProvider.updateUser(any(), any())).thenReturn(new UserResultDto(true, List.of()));
		mockMvc.perform(post("/users/admin/edit").param("username", "admin").param("email", "a@example.com")
				.param("attributeName", "nr").param("attributeValue", "6").param("groups", "g1"));
		verify(identityProvider).updateUser("admin", new UpdateUserRequestDto("admin", "", "", "", null, null, null, null, null, null));
	}

	@Test
	void sessionText() {
		assertEquals("Not logged in", session(false, null, false));
		assertEquals("Not logged in", session(false, Duration.ofSeconds(-1), false));
		assertEquals("Disabled", session(true, Duration.ofMinutes(10), false));
		assertEquals("Active, less than a minute left", session(false, Duration.ofSeconds(30), false));
		assertEquals("Active, 24 min left", session(false, Duration.ofMinutes(24).plusSeconds(30), false));
		assertEquals("Active, 9 h 12 min left", session(false, Duration.ofMinutes(9 * 60 + 12), false));
		assertEquals("Active, 2 h left", session(false, Duration.ofHours(2), false));
		assertEquals("Active, 27 days left (Remember me)", session(false, Duration.ofDays(27).plusHours(3), true));
	}
}
