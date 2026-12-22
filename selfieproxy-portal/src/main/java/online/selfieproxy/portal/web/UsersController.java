package online.selfieproxy.portal.web;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.CreateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.UpdateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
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
	public record UserRow(String username, String name, String email, String groups, boolean isAdmin, boolean disabled, String lastLogin, String lastLoginText,
			String session) {
	}

	@GetMapping("/users")
	public String list(Model model) {
		List<UserSummaryDto> all = identityProviderClient.listUsers();
		Map<String, String> groupNames = identityProviderClient.listUserGroups().stream()
				.collect(Collectors.toMap(UserGroupDto::id, UserGroupDto::name, (a, b) -> a, LinkedHashMap::new));
		Instant now = Instant.now();
		List<UserRow> rows = all.stream()
				.sorted(Comparator.comparing((UserSummaryDto u) -> !u.isAdmin()).thenComparing(UserSummaryDto::username))
				.map(u -> row(u, groupNames, now))
				.toList();

		model.addAttribute("users", rows);
		return "users";
	}

	private static UserRow row(UserSummaryDto user, Map<String, String> groupNames, Instant now) {
		Instant lastLogin = user.lastLoginAt();
		return new UserRow(user.username(), fullName(user), user.email(), groupsText(user, groupNames), user.isAdmin(), user.disabled(),
				lastLogin == null ? null : lastLogin.toString(), lastLogin == null ? null : DISPLAY.format(lastLogin),
				sessionText(user, now));
	}

	private static String groupsText(UserSummaryDto user, Map<String, String> groupNames) {
		return user.isAdmin() ? "" : groupNames.entrySet().stream()
				.filter(group -> user.groups() != null && user.groups().contains(group.getKey()))
				.map(Map.Entry::getValue).collect(Collectors.joining(", "));
	}

	static String fullName(UserSummaryDto user) {
		return Stream.of(user.firstName(), user.lastName()).filter(Objects::nonNull).collect(Collectors.joining(" "));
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

	/** One line of the Attributes list on the edit page. */
	public record AttributeRow(String name, String value) {
	}

	/** Read from the request itself: a List parameter would split a single value that contains a comma. */
	private static List<AttributeRow> submittedAttributes(HttpServletRequest request) {
		String[] names = request.getParameterValues("attributeName");
		String[] values = request.getParameterValues("attributeValue");
		List<AttributeRow> rows = new ArrayList<>();
		for (int i = 0; names != null && values != null && i < Math.min(names.length, values.length); i++) {
			if (!names[i].isBlank() || !values[i].isBlank()) {
				rows.add(new AttributeRow(names[i], values[i]));
			}
		}
		return rows;
	}

	private void addGroups(Model model, List<String> selected) {
		model.addAttribute("userGroups", identityProviderClient.listUserGroups());
		model.addAttribute("selectedGroups", selected == null ? List.of() : selected);
	}

	private static List<String> submittedGroups(HttpServletRequest request) {
		String[] groups = request.getParameterValues("groups");
		return groups == null ? List.of() : List.of(groups);
	}

	private static Map<String, Object> toMap(List<AttributeRow> rows) {
		Map<String, Object> attributes = new LinkedHashMap<>();
		rows.forEach(row -> attributes.put(row.name().trim(), row.value()));
		return attributes;
	}

	private static List<AttributeRow> toRows(Map<String, Object> attributes) {
		return attributes == null ? List.of() : attributes.entrySet().stream()
				.map(entry -> new AttributeRow(entry.getKey(), entry.getValue() == null ? "" : entry.getValue().toString()))
				.toList();
	}

	private static void addProfile(Model model, String firstName, String lastName, String email, List<AttributeRow> attributes) {
		model.addAttribute("firstName", firstName);
		model.addAttribute("lastName", lastName);
		model.addAttribute("email", email);
		model.addAttribute("attributes", attributes);
	}

	@GetMapping("/users/new")
	public String newUserPage(Model model) {
		model.addAttribute("isNew", true);
		model.addAttribute("isAdminRow", false);
		model.addAttribute("username", "");
		addProfile(model, "", "", "", List.of());
		addGroups(model, null);
		return "edit-user";
	}

	@PostMapping("/users/new")
	public String createUser(@RequestParam(defaultValue = "") String username, @RequestParam String password,
			@RequestParam String confirmPassword, @RequestParam(defaultValue = "") String firstName,
			@RequestParam(defaultValue = "") String lastName, @RequestParam(defaultValue = "") String email,
			Model model, HttpServletRequest request) {
		List<AttributeRow> attributes = submittedAttributes(request);
		addProfile(model, firstName, lastName, email, attributes);
		model.addAttribute("isNew", true);
		model.addAttribute("isAdminRow", false);
		model.addAttribute("username", username);

		UserResultDto result = identityProviderClient
				.createUser(new CreateUserRequestDto(username, password, confirmPassword, firstName, lastName, email, toMap(attributes), submittedGroups(request)));
		if (!result.success()) {
			addGroups(model, submittedGroups(request));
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
		model.addAttribute("originalUsername", username);
		model.addAttribute("username", username);
		model.addAttribute("enabled", !user.get().disabled());
		addProfile(model, user.get().firstName(), user.get().lastName(), user.get().email(), toRows(user.get().attributes()));
		addGroups(model, user.get().groups());
		return "edit-user";
	}

	@PostMapping("/users/{username}/edit")
	public String updateUser(@PathVariable String username, @RequestParam(name = "username", defaultValue = "") String newUsername,
			@RequestParam(required = false, defaultValue = "") String currentPassword,
			@RequestParam(required = false, defaultValue = "") String newPassword,
			@RequestParam(required = false, defaultValue = "") String confirmNewPassword,
			@RequestParam(required = false, defaultValue = "false") boolean enabled,
			@RequestParam(defaultValue = "") String firstName, @RequestParam(defaultValue = "") String lastName,
			@RequestParam(defaultValue = "") String email, Model model, HttpServletRequest request, HttpServletResponse response) throws IOException {
		Optional<UserSummaryDto> user = identityProviderClient.findUser(username);
		if (user.isEmpty()) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "Unknown user.");
			return null;
		}

		boolean isAdminRow = user.get().isAdmin();
		model.addAttribute("isNew", false);
		model.addAttribute("isAdminRow", isAdminRow);
		// The form's address: the username typed may be a new one that was refused.
		model.addAttribute("originalUsername", username);
		model.addAttribute("username", newUsername.trim());
		model.addAttribute("enabled", enabled);
		List<AttributeRow> attributes = submittedAttributes(request);
		addProfile(model, firstName, lastName, email, attributes);

		Boolean disabled = isAdminRow ? null : !enabled;
		UserResultDto result = identityProviderClient.updateUser(username,
				isAdminRow
						? new UpdateUserRequestDto(newUsername, currentPassword, newPassword, confirmNewPassword, null, null, null, null, null, null)
						: new UpdateUserRequestDto(newUsername, currentPassword, newPassword, confirmNewPassword, disabled,
								firstName, lastName, email, toMap(attributes), submittedGroups(request)));
		if (!result.success()) {
			addGroups(model, submittedGroups(request));
			model.addAttribute("errors", result.errors());
			return "edit-user";
		}
		boolean changingPassword = !newPassword.isEmpty() || !confirmNewPassword.isEmpty();
		// Left empty, the email became the username.
		boolean renamed = !(newUsername.isBlank() ? email : newUsername).trim().equals(username);
		// The user stays logged in at identity-provider, so the next request silently starts a session with the new groups.
		boolean groupsChanged = !Set.copyOf(submittedGroups(request))
				.equals(user.get().groups() == null ? Set.of() : Set.copyOf(user.get().groups()));
		if (!isAdminRow && (!enabled || changingPassword || renamed || groupsChanged)) {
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
