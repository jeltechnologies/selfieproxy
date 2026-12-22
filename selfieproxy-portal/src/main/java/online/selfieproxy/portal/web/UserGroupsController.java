package online.selfieproxy.portal.web;

import java.io.IOException;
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
import online.selfieproxy.portal.config.OidcProperties;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserSummaryDto;

/**
 * The "User groups" Settings-menu page. The groups and who is in them live in
 * selfieproxy-identity-provider, which servers they give access to in ServerStore. Like the
 * Users page, it has no meaning with an external IdP, see LoginScreenController.
 */
@Controller
public class UserGroupsController {

	private static final Logger log = LoggerFactory.getLogger(UserGroupsController.class);

	private final IdentityProviderClient identityProviderClient;
	private final BoringProxyClient boringProxyClient;
	private final ServerStore serverStore;
	private final OidcProperties oidcProperties;

	public UserGroupsController(IdentityProviderClient identityProviderClient, BoringProxyClient boringProxyClient,
			ServerStore serverStore, OidcProperties oidcProperties) {
		this.identityProviderClient = identityProviderClient;
		this.boringProxyClient = boringProxyClient;
		this.serverStore = serverStore;
		this.oidcProperties = oidcProperties;
	}

	public record GroupRow(String id, String name, int users, long servers) {
	}

	/** One checkbox. label: the username, with the full name if there is one. */
	public record UserOption(String username, String label, boolean selected) {
	}

	@GetMapping("/user-groups")
	public String list(Model model, HttpServletResponse response) throws IOException {
		if (blockExternalOidc(response)) {
			return null;
		}
		List<Server> protectedServers = serverStore.values().stream()
				.filter(server -> server.hasWeb() && server.web().isSsoProtected())
				.toList();
		model.addAttribute("groups", identityProviderClient.listUserGroups().stream()
				.map(group -> new GroupRow(group.id(), group.name(), group.users(),
						protectedServers.stream().filter(server -> server.web().groupsOrEmpty().contains(group.id())).count()))
				.toList());
		return "user-groups";
	}

	@GetMapping("/user-groups/new")
	public String newGroup(Model model, HttpServletResponse response) throws IOException {
		return blockExternalOidc(response) ? null : form(model, null, "", "", List.of(), null);
	}

	@PostMapping("/user-groups/new")
	public String add(@RequestParam(defaultValue = "") String name, @RequestParam(required = false) List<String> users,
			Model model, HttpServletResponse response) throws IOException {
		if (blockExternalOidc(response)) {
			return null;
		}
		UserGroupResultDto result = identityProviderClient.addUserGroup(name);
		return result.error() == null ? saveUsers(result.id(), users) : form(model, null, "", name, orEmpty(users), result.error());
	}

	@GetMapping("/user-groups/{id}/edit")
	public String editGroup(@PathVariable String id, Model model, HttpServletResponse response) throws IOException {
		Optional<UserGroupDto> group = existing(id, response);
		if (group.isEmpty()) {
			return null;
		}
		List<String> members = identityProviderClient.listUsers().stream()
				.filter(user -> user.groups() != null && user.groups().contains(id))
				.map(UserSummaryDto::username)
				.toList();
		return form(model, id, group.get().name(), group.get().name(), members, null);
	}

	@PostMapping("/user-groups/{id}/edit")
	public String rename(@PathVariable String id, @RequestParam(defaultValue = "") String name,
			@RequestParam(required = false) List<String> users, Model model, HttpServletResponse response) throws IOException {
		Optional<UserGroupDto> group = existing(id, response);
		if (group.isEmpty()) {
			return null;
		}
		UserGroupResultDto result = identityProviderClient.renameUserGroup(id, name);
		return result.error() == null ? saveUsers(id, users) : form(model, id, group.get().name(), name, orEmpty(users), result.error());
	}

	/**
	 * The live tunnels keep the id of the removed group, so that none has to be interrupted: it is never
	 * used again and nobody is in it any more. Ending the sessions makes that true at once instead of at
	 * the next regular check.
	 */
	@PostMapping("/user-groups/{id}/delete")
	public String remove(@PathVariable String id, HttpServletResponse response) throws IOException {
		if (blockExternalOidc(response)) {
			return null;
		}
		List<String> members = identityProviderClient.listUsers().stream()
				.filter(user -> user.groups() != null && user.groups().contains(id))
				.map(UserSummaryDto::username)
				.toList();
		identityProviderClient.deleteUserGroup(id);
		serverStore.removeUserGroup(id);
		endSessions(members);
		return "redirect:/user-groups";
	}

	private String saveUsers(String id, List<String> users) {
		endSessions(identityProviderClient.setUserGroupMembers(id, orEmpty(users)));
		return "redirect:/user-groups";
	}

	/** They stay logged in at identity-provider, so their next request silently starts a session with the new groups. */
	private void endSessions(List<String> usernames) {
		for (String username : usernames) {
			try {
				boringProxyClient.endSsoSessions(username);
			} catch (RuntimeException e) {
				log.warn("Could not end the sessions of {}, access changes at their next regular check instead: {}", username, e.getMessage());
			}
		}
	}

	private static List<String> orEmpty(List<String> users) {
		return users == null ? List.of() : users;
	}

	private static String label(UserSummaryDto user) {
		String fullName = UsersController.fullName(user);
		return fullName == null || fullName.isBlank() ? user.username() : user.username() + " (" + fullName + ")";
	}

	private String form(Model model, String id, String originalName, String name, List<String> selected, String error) {
		model.addAttribute("users", identityProviderClient.listUsers().stream()
				.filter(user -> !user.isAdmin())
				.map(user -> new UserOption(user.username(), label(user), selected.contains(user.username())))
				.toList());
		model.addAttribute("isNew", id == null);
		model.addAttribute("id", id);
		model.addAttribute("originalName", originalName);
		model.addAttribute("name", name);
		model.addAttribute("error", error);
		return "edit-user-group";
	}

	private Optional<UserGroupDto> existing(String id, HttpServletResponse response) throws IOException {
		if (blockExternalOidc(response)) {
			return Optional.empty();
		}
		Optional<UserGroupDto> group = identityProviderClient.listUserGroups().stream().filter(g -> g.id().equals(id)).findFirst();
		if (group.isEmpty()) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "Unknown user group.");
		}
		return group;
	}

	private boolean blockExternalOidc(HttpServletResponse response) throws IOException {
		if (oidcProperties.isExternal()) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND);
			return true;
		}
		return false;
	}
}
