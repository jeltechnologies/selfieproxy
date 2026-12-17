package online.selfieproxy.portal.web;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.CreateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.UpdateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.UserResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserSummaryDto;

/**
 * Admin-only management of non-admin Users, sharing the portal's own
 * look/topbar (see fragments/layout.html) -- data and validation stay in
 * selfieproxy-identity-provider (UserStore/AdminUserStore/PasswordPolicy),
 * reached here only through IdentityProviderClient. The portal's already-registered
 * SessionInterceptor gates every route below on a verified admin session, the
 * same as every other portal page -- no separate admin check needed here,
 * unlike identity-provider's old UsersController which had to hand-roll one.
 */
@Controller
public class UsersController {

	private static final Logger log = LoggerFactory.getLogger(UsersController.class);
	/** The fallback text of a time; users.js replaces it with the browser's local time. */
	private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

	private final IdentityProviderClient identityProviderClient;
	private final BoringProxyClient boringProxyClient;

	public UsersController(IdentityProviderClient identityProviderClient, BoringProxyClient boringProxyClient) {
		this.identityProviderClient = identityProviderClient;
		this.boringProxyClient = boringProxyClient;
	}

	/** One row of the Users list. lastLogin is ISO-8601 for the browser, lastLoginText its UTC fallback; both null if never. */
	public record UserRow(String username, boolean isAdmin, boolean disabled, String lastLogin, String lastLoginText,
			String session) {
	}

	@GetMapping("/users")
	public String list(Model model) {
		List<UserSummaryDto> all = identityProviderClient.listUsers();
		Instant now = Instant.now();
		List<UserRow> rows = all.stream()
				.sorted(Comparator.comparing((UserSummaryDto u) -> !u.isAdmin()).thenComparing(UserSummaryDto::username))
				.map(u -> row(u, now))
				.toList();

		model.addAttribute("users", rows);
		return "users";
	}

	private static UserRow row(UserSummaryDto user, Instant now) {
		Instant lastLogin = user.lastLoginAt();
		return new UserRow(user.username(), user.isAdmin(), user.disabled(),
				lastLogin == null ? null : lastLogin.toString(), lastLogin == null ? null : DISPLAY.format(lastLogin),
				sessionText(user, now));
	}

	static String sessionText(UserSummaryDto user, Instant now) {
		if (user.disabled()) {
			return "Disabled";
		}
		if (user.sessionEndsAt() == null || !user.sessionEndsAt().isAfter(now)) {
			return "Not logged in";
		}
		return "Active, " + remaining(Duration.between(now, user.sessionEndsAt())) + " left"
				+ (user.rememberMe() ? " (Remember me)" : "");
	}

	private static String remaining(Duration left) {
		long minutes = left.toMinutes();
		if (minutes < 1) {
			return "less than a minute";
		}
		if (minutes < 60) {
			return minutes + " min";
		}
		if (left.toHours() < 48) {
			long hours = left.toHours();
			long rest = minutes - hours * 60;
			return hours + " h" + (rest > 0 ? " " + rest + " min" : "");
		}
		return left.toDays() + " days";
	}

	/** The regular check would end them within 5 minutes anyway, so a failure here is only logged. */
	private void endSessions(String username) {
		try {
			boringProxyClient.endSsoSessions(username);
		} catch (RuntimeException e) {
			log.warn("Could not log {} out of every server at once, their sessions end at the next regular check instead: {}",
					username, e.getMessage());
		}
	}

	@GetMapping("/users/new")
	public String newUserPage(Model model) {
		model.addAttribute("isNew", true);
		model.addAttribute("isAdminRow", false);
		model.addAttribute("username", "");
		return "edit-user";
	}

	@PostMapping("/users/new")
	public String createUser(@RequestParam String username, @RequestParam String password,
			@RequestParam String confirmPassword, Model model) {
		model.addAttribute("isNew", true);
		model.addAttribute("isAdminRow", false);
		model.addAttribute("username", username);

		UserResultDto result = identityProviderClient
				.createUser(new CreateUserRequestDto(username, password, confirmPassword));
		if (!result.success()) {
			model.addAttribute("errors", result.errors());
			return "edit-user";
		}
		return "redirect:/users";
	}

	@GetMapping("/users/{username}/edit")
	public String editUserPage(@PathVariable String username, Model model, HttpServletResponse response)
			throws IOException {
		Optional<UserSummaryDto> user = identityProviderClient.findUser(username);
		if (user.isEmpty()) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "Unknown user.");
			return null;
		}
		model.addAttribute("isNew", false);
		model.addAttribute("isAdminRow", user.get().isAdmin());
		model.addAttribute("username", username);
		model.addAttribute("enabled", !user.get().disabled());
		return "edit-user";
	}

	@PostMapping("/users/{username}/edit")
	public String updateUser(@PathVariable String username, @RequestParam("username") String newUsername,
			@RequestParam(required = false, defaultValue = "") String currentPassword,
			@RequestParam(required = false, defaultValue = "") String newPassword,
			@RequestParam(required = false, defaultValue = "") String confirmNewPassword,
			@RequestParam(required = false, defaultValue = "false") boolean enabled, Model model,
			HttpServletResponse response) throws IOException {
		Optional<UserSummaryDto> user = identityProviderClient.findUser(username);
		if (user.isEmpty()) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "Unknown user.");
			return null;
		}

		boolean isAdminRow = user.get().isAdmin();
		model.addAttribute("isNew", false);
		model.addAttribute("isAdminRow", isAdminRow);
		model.addAttribute("username", newUsername.trim());
		model.addAttribute("enabled", enabled);

		Boolean disabled = isAdminRow ? null : !enabled;
		UserResultDto result = identityProviderClient.updateUser(username,
				new UpdateUserRequestDto(newUsername, currentPassword, newPassword, confirmNewPassword, disabled));
		if (!result.success()) {
			model.addAttribute("errors", result.errors());
			return "edit-user";
		}
		boolean changingPassword = !newPassword.isEmpty() || !confirmNewPassword.isEmpty();
		boolean renamed = !newUsername.trim().equals(username);
		if (!isAdminRow && (!enabled || changingPassword || renamed)) {
			endSessions(username);
		}
		return "redirect:/users";
	}

	@PostMapping("/users/{username}/delete")
	public String deleteUser(@PathVariable String username) {
		identityProviderClient.deleteUser(username);
		endSessions(username);
		return "redirect:/users";
	}
}
