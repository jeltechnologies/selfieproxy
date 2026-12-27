package online.selfieproxy.identityprovider.internalapi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.domain.AdminUser;
import online.selfieproxy.identityprovider.domain.AdminUserStore;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.IdpSessionService.ActiveLogin;
import online.selfieproxy.identityprovider.domain.LegacyPasswordVerifier;
import online.selfieproxy.identityprovider.domain.PasswordPolicy;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserGroup;
import online.selfieproxy.identityprovider.domain.UserGroupStore;
import online.selfieproxy.identityprovider.domain.UserProfiles;
import online.selfieproxy.identityprovider.domain.UserStore;
import online.selfieproxy.identityprovider.domain.UserStore.TakenException;
import online.selfieproxy.identityprovider.internalapi.dto.ApiErrorDto;
import online.selfieproxy.identityprovider.internalapi.dto.CreateUserRequestDto;
import online.selfieproxy.identityprovider.internalapi.dto.UpdateUserRequestDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserExportDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserResultDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserSummaryDto;

/**
 * Backend for selfieproxy-portal's Users UI -- data/validation stay here
 * (UserStore/AdminUserStore/PasswordPolicy never leave this service), only the
 * front-end moved to the portal. Reachable only over the second, unpublished
 * Tomcat connector InternalApiFilterConfig/TomcatInternalConnectorConfig set
 * up (see internal-api.port) -- never routed to from the public internet.
 *
 * Every handler here is a direct port of what UsersController used to do in
 * this same service; the only thing that changed is the transport (JSON in/out
 * instead of Model/Thymeleaf) and that requireAdmin()'s IdpSessionService
 * check is gone -- callers of this API are authenticated at the network/token
 * level (InternalApiFilterConfig), not per-request via a browser session.
 */
@RestController
public class InternalUsersController {

	private static final String UNKNOWN_GROUP = "A selected user group no longer exists.";

	private final UserStore userStore;
	private final UserGroupStore userGroupStore;
	private final AdminUserStore adminUserStore;
	private final PasswordEncoder passwordEncoder;
	private final PasswordPolicy passwordPolicy;
	private final IdpSessionService idpSessionService;

	public InternalUsersController(UserStore userStore, UserGroupStore userGroupStore, AdminUserStore adminUserStore, PasswordEncoder passwordEncoder,
			PasswordPolicy passwordPolicy, IdpSessionService idpSessionService) {
		this.userStore = userStore;
		this.userGroupStore = userGroupStore;
		this.adminUserStore = adminUserStore;
		this.passwordEncoder = passwordEncoder;
		this.passwordPolicy = passwordPolicy;
		this.idpSessionService = idpSessionService;
	}

	@GetMapping("/internal/users")
	public List<UserSummaryDto> list() {
		Map<String, ActiveLogin> active = idpSessionService.activeLogins();
		List<UserSummaryDto> result = new ArrayList<>();
		result.add(adminSummary(adminUserStore.load(), active));
		userStore.list().stream()
				.sorted(Comparator.comparing(User::username))
				.forEach(u -> result.add(userSummary(u, active)));
		return result;
	}

	@GetMapping("/internal/users/{username}")
	public ResponseEntity<?> get(@PathVariable String username) {
		Map<String, ActiveLogin> active = idpSessionService.activeLogins();
		AdminUser admin = adminUserStore.load();
		if (username.equals(admin.username())) {
			return ResponseEntity.ok(adminSummary(admin, active));
		}
		Optional<User> user = userStore.find(username);
		if (user.isEmpty()) {
			return notFound();
		}
		return ResponseEntity.ok(userSummary(user.get(), active));
	}

	private static UserSummaryDto adminSummary(AdminUser admin, Map<String, ActiveLogin> active) {
		ActiveLogin login = active.get(admin.username());
		return new UserSummaryDto(admin.username(), true, false, admin.lastLoginAt(),
				login == null ? null : login.endsAt(), login != null && login.rememberMe(), null, null, null, null, null);
	}

	private static UserSummaryDto userSummary(User user, Map<String, ActiveLogin> active) {
		ActiveLogin login = user.disabled() ? null : active.get(user.username());
		return new UserSummaryDto(user.username(), false, user.disabled(), user.lastLoginAt(),
				login == null ? null : login.endsAt(), login != null && login.rememberMe(),
				user.firstName(), user.lastName(), user.email(), user.attributes(), List.copyOf(user.groups()));
	}

	@PostMapping("/internal/users")
	public UserResultDto create(@RequestBody CreateUserRequestDto request) {
		String email = UserProfiles.blankToNull(request.email());
		String username = usernameOrEmail(request.username(), email);
		String identityError = identityError(username, email);
		if (identityError != null) {
			return UserResultDto.failure(List.of(identityError));
		}
		if (hasUnknownGroup(request.groups())) {
			return UserResultDto.failure(List.of(UNKNOWN_GROUP));
		}

		List<String> errors = passwordPolicy.validate(request.password(), request.confirmPassword(), false);
		if (!errors.isEmpty()) {
			return UserResultDto.failure(errors);
		}

		try {
			userStore.add(new User(username, passwordEncoder.encode(request.password()))
					.withProfile(UserProfiles.blankToNull(request.firstName()), UserProfiles.blankToNull(request.lastName()),
							email, request.attributes() == null ? null : UserProfiles.attributes(request.attributes()))
					.withGroups(request.groups() == null ? List.of() : request.groups()));
		} catch (TakenException e) {
			return UserResultDto.failure(List.of(e.getMessage()));
		}
		return UserResultDto.ok();
	}

	@PutMapping("/internal/users/{username}")
	public ResponseEntity<?> update(@PathVariable String username, @RequestBody UpdateUserRequestDto request) {
		boolean isAdminRow = username.equals(adminUserStore.load().username());
		if (!isAdminRow && userStore.find(username).isEmpty()) {
			return notFound();
		}

		String email = isAdminRow ? null : UserProfiles.blankToNull(request.email());
		String newUsername = usernameOrEmail(request.newUsername(), email);
		String identityError = isAdminRow ? adminUsernameError(newUsername) : identityError(newUsername, email);
		if (identityError != null) {
			return ResponseEntity.ok(UserResultDto.failure(List.of(identityError)));
		}
		if (!isAdminRow && hasUnknownGroup(request.groups())) {
			return ResponseEntity.ok(UserResultDto.failure(List.of(UNKNOWN_GROUP)));
		}

		String newPassword = request.newPassword() == null ? "" : request.newPassword();
		String confirmNewPassword = request.confirmNewPassword() == null ? "" : request.confirmNewPassword();
		String currentPassword = request.currentPassword() == null ? "" : request.currentPassword();

		// Blank new-password fields mean "leave the password as-is" -- the
		// password section on the edit page is optional, unlike the required
		// fields used when adding a brand-new user.
		boolean changingPassword = !newPassword.isEmpty() || !confirmNewPassword.isEmpty();
		AdminUser adminUser = isAdminRow ? adminUserStore.load() : null;
		if (changingPassword) {
			if (isAdminRow) {
				if (!passwordEncoder.matches(currentPassword, adminUser.passwordHash())) {
					return ResponseEntity.ok(UserResultDto.failure(List.of("Current password is incorrect.")));
				}
			}
			List<String> errors = passwordPolicy.validate(newPassword, confirmNewPassword, isAdminRow);
			if (!errors.isEmpty()) {
				return ResponseEntity.ok(UserResultDto.failure(errors));
			}
		}

		if (isAdminRow) {
			String passwordHash = changingPassword ? passwordEncoder.encode(newPassword) : adminUser.passwordHash();
			adminUserStore.save(adminUser.withLogin(newUsername, passwordHash));
		} else {
			String passwordHash = changingPassword ? passwordEncoder.encode(newPassword) : null;
			try {
				userStore.update(username, user -> {
					User changed = user.withUsername(newUsername)
							.withProfile(UserProfiles.blankToNull(request.firstName()), UserProfiles.blankToNull(request.lastName()),
									email, request.attributes() == null ? user.attributes() : UserProfiles.attributes(request.attributes()));
					if (request.groups() != null) {
						changed = changed.withGroups(request.groups());
					}
					if (passwordHash != null) {
						changed = changed.withCredentials(passwordHash, null);
					}
					return request.disabled() == null ? changed : changed.withDisabled(request.disabled());
				});
			} catch (TakenException e) {
				return ResponseEntity.ok(UserResultDto.failure(List.of(e.getMessage())));
			}
			boolean disabling = Boolean.TRUE.equals(request.disabled());
			if (changingPassword || disabling || !newUsername.equals(username)) {
				idpSessionService.endLoginsOf(username);
			}
		}
		return ResponseEntity.ok(UserResultDto.ok());
	}

	/** Every non-admin User with their password hash, for a configuration export -- the admin account is never included. */
	@GetMapping("/internal/users-export")
	public List<UserExportDto> export() {
		return userStore.list().stream()
				.sorted(Comparator.comparing(User::username))
				.map(u -> new UserExportDto(u.username(), u.passwordHash(), u.disabled(), u.legacyPasswordHash(),
						u.firstName(), u.lastName(), u.email(), u.attributes(), List.copyOf(u.groups()), u.id()))
				.toList();
	}

	/**
	 * Creates a User from a configuration export, or replaces the password hash of an existing one
	 * with the same username. Takes the hash as-is rather than a password, so PasswordPolicy doesn't
	 * apply -- the password already passed it on the server the export came from. A user imported from
	 * Keycloak who hasn't logged in yet comes with only a legacyPasswordHash, kept as such: their first
	 * login here replaces it with bcrypt, as it would have on the original server.
	 */
	@PostMapping("/internal/users-import")
	public UserResultDto importUser(@RequestBody UserExportDto request) {
		String username = request.username() == null ? "" : request.username().trim();
		if (username.isEmpty() || containsWhitespace(username)) {
			return UserResultDto.failure(List.of("Invalid user name."));
		}
		if (username.equals(adminUserStore.load().username())) {
			return UserResultDto.failure(List.of("This user name is used by the admin on this server."));
		}
		String email = UserProfiles.blankToNull(request.email());
		String identityError = identityError(username, email);
		if (identityError != null) {
			return UserResultDto.failure(List.of(identityError));
		}
		boolean bcrypt = isBcryptHash(request.passwordHash());
		boolean legacy = request.passwordHash() == null
				&& LegacyPasswordVerifier.parse(request.legacyPasswordHash()).isPresent();
		if (!bcrypt && !legacy) {
			return UserResultDto.failure(List.of("The password in the configuration export is not in a supported format."));
		}
		String passwordHash = bcrypt ? request.passwordHash() : null;
		String legacyPasswordHash = bcrypt ? null : request.legacyPasswordHash();
		UnaryOperator<User> restore = user -> {
			User restored = user.withCredentials(passwordHash, legacyPasswordHash).withDisabled(request.disabled());
			// OIDC clients know the user by this id.
			if (UserProfiles.blankToNull(request.id()) != null && userStore.findById(request.id()).isEmpty()) {
				restored = restored.withId(request.id());
			}
			if (request.groups() != null) {
				restored = restored.withGroups(request.groups().stream().filter(id -> !hasUnknownGroup(List.of(id))).toList());
			}
			return request.attributes() == null ? restored
					: restored.withProfile(request.firstName(), request.lastName(), email, request.attributes());
		};
		try {
			if (userStore.find(username).isPresent()) {
				userStore.update(username, restore);
			} else {
				userStore.add(restore.apply(new User(username, null)));
			}
		} catch (TakenException e) {
			return UserResultDto.failure(List.of(e.getMessage()));
		}
		if (request.disabled() || legacy) {
			idpSessionService.endLoginsOf(username);
		}
		return UserResultDto.ok();
	}

	/** Eg. removed in another browser tab in the meantime. */
	private boolean hasUnknownGroup(List<String> groups) {
		return groups != null && !userGroupStore.list().stream().map(UserGroup::id).toList().containsAll(groups);
	}

	private static boolean isBcryptHash(String hash) {
		return hash != null && hash.matches("^\\$2[aby]?\\$\\d{2}\\$[./A-Za-z0-9]{53}$");
	}

	@DeleteMapping("/internal/users/{username}")
	public ResponseEntity<?> delete(@PathVariable String username) {
		if (username.equals(adminUserStore.load().username())) {
			return ResponseEntity.badRequest().body(new ApiErrorDto("The admin user cannot be removed."));
		}
		userStore.remove(username);
		idpSessionService.endLoginsOf(username);
		return ResponseEntity.noContent().build();
	}

	private static boolean containsWhitespace(String username) {
		return username.chars().anyMatch(Character::isWhitespace);
	}

	private static String usernameOrEmail(String username, String email) {
		String typed = UserProfiles.blankToNull(username);
		return typed != null ? typed : email;
	}

	/** Why a User can't have this username and email, or null. Whether another User has them is up to UserStore. */
	private String identityError(String username, String email) {
		if (username == null) {
			return "Enter an email address or a user name.";
		}
		if (email != null && !UserProfiles.isEmail(email)) {
			return "That is not a valid email address.";
		}
		if (containsWhitespace(username)) {
			return "User name must not contain spaces.";
		}
		String adminUsername = adminUserStore.load().username();
		if (username.equals(adminUsername)) {
			return "That user name is already in use.";
		}
		if (adminUsername.equalsIgnoreCase(email)) {
			return "That email address is already in use.";
		}
		return null;
	}

	private String adminUsernameError(String username) {
		if (username == null) {
			return "User name must not be blank.";
		}
		if (containsWhitespace(username)) {
			return "User name must not contain spaces.";
		}
		return userStore.findByLogin(username).isPresent() ? "That user name is already in use." : null;
	}

	private static ResponseEntity<ApiErrorDto> notFound() {
		return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiErrorDto("Unknown user."));
	}
}
