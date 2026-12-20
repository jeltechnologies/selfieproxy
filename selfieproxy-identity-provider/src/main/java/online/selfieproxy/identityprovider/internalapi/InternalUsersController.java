package online.selfieproxy.identityprovider.internalapi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
import online.selfieproxy.identityprovider.domain.UserStore;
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

	private final UserStore userStore;
	private final AdminUserStore adminUserStore;
	private final PasswordEncoder passwordEncoder;
	private final PasswordPolicy passwordPolicy;
	private final IdpSessionService idpSessionService;

	public InternalUsersController(UserStore userStore, AdminUserStore adminUserStore, PasswordEncoder passwordEncoder,
			PasswordPolicy passwordPolicy, IdpSessionService idpSessionService) {
		this.userStore = userStore;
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
				login == null ? null : login.endsAt(), login != null && login.rememberMe());
	}

	private static UserSummaryDto userSummary(User user, Map<String, ActiveLogin> active) {
		ActiveLogin login = user.disabled() ? null : active.get(user.username());
		return new UserSummaryDto(user.username(), false, user.disabled(), user.lastLoginAt(),
				login == null ? null : login.endsAt(), login != null && login.rememberMe());
	}

	@PostMapping("/internal/users")
	public UserResultDto create(@RequestBody CreateUserRequestDto request) {
		String trimmedUsername = request.username() == null ? "" : request.username().trim();
		if (trimmedUsername.isEmpty()) {
			return UserResultDto.failure(List.of("Username must not be blank."));
		}
		if (containsWhitespace(trimmedUsername)) {
			return UserResultDto.failure(List.of("Username must not contain spaces."));
		}
		if (usernameTaken(trimmedUsername, null)) {
			return UserResultDto.failure(List.of("That username is already in use."));
		}

		List<String> errors = passwordPolicy.validate(request.password(), request.confirmPassword(), (String) null);
		if (!errors.isEmpty()) {
			return UserResultDto.failure(errors);
		}

		try {
			userStore.add(new User(trimmedUsername, passwordEncoder.encode(request.password())));
		} catch (IllegalStateException e) {
			// Lost a race with a concurrent add of the same username -- the
			// usernameTaken() pre-check above already caught the common case.
			return UserResultDto.failure(List.of("That username is already in use."));
		}
		return UserResultDto.ok();
	}

	@PutMapping("/internal/users/{username}")
	public ResponseEntity<?> update(@PathVariable String username, @RequestBody UpdateUserRequestDto request) {
		boolean isAdminRow = username.equals(adminUserStore.load().username());
		if (!isAdminRow && userStore.find(username).isEmpty()) {
			return notFound();
		}

		String trimmedUsername = request.newUsername() == null ? "" : request.newUsername().trim();
		if (trimmedUsername.isEmpty()) {
			return ResponseEntity.ok(UserResultDto.failure(List.of("Username must not be blank.")));
		}
		if (containsWhitespace(trimmedUsername)) {
			return ResponseEntity.ok(UserResultDto.failure(List.of("Username must not contain spaces.")));
		}
		if (!trimmedUsername.equals(username) && usernameTaken(trimmedUsername, isAdminRow ? null : username)) {
			return ResponseEntity.ok(UserResultDto.failure(List.of("That username is already in use.")));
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
				List<String> errors = passwordPolicy.validate(newPassword, confirmNewPassword, adminUser);
				if (!errors.isEmpty()) {
					return ResponseEntity.ok(UserResultDto.failure(errors));
				}
			} else {
				User user = userStore.find(username).orElseThrow();
				List<String> errors = passwordPolicy.validate(newPassword, confirmNewPassword, user.passwordHash());
				if (!errors.isEmpty()) {
					return ResponseEntity.ok(UserResultDto.failure(errors));
				}
			}
		}

		if (isAdminRow) {
			String passwordHash = changingPassword ? passwordEncoder.encode(newPassword) : adminUser.passwordHash();
			adminUserStore.save(new AdminUser(trimmedUsername, passwordHash, adminUser.mustChangePassword(), adminUser.lastLoginAt()));
		} else {
			try {
				userStore.rename(username, trimmedUsername);
			} catch (IllegalStateException e) {
				// Lost a race with a concurrent add/rename onto the same username --
				// the usernameTaken() pre-check above already caught the common case.
				return ResponseEntity.ok(UserResultDto.failure(List.of("That username is already in use.")));
			}
			if (changingPassword) {
				userStore.updatePassword(trimmedUsername, passwordEncoder.encode(newPassword));
			}
			if (request.disabled() != null) {
				userStore.setDisabled(trimmedUsername, request.disabled());
			}
			boolean disabling = Boolean.TRUE.equals(request.disabled());
			if (changingPassword || disabling || !trimmedUsername.equals(username)) {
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
				.map(u -> new UserExportDto(u.username(), u.passwordHash(), u.disabled(), u.legacyPasswordHash()))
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
			return UserResultDto.failure(List.of("Invalid username."));
		}
		if (username.equals(adminUserStore.load().username())) {
			return UserResultDto.failure(List.of("This username is used by the admin on this server."));
		}
		boolean bcrypt = isBcryptHash(request.passwordHash());
		boolean legacy = request.passwordHash() == null
				&& LegacyPasswordVerifier.parse(request.legacyPasswordHash()).isPresent();
		if (!bcrypt && !legacy) {
			return UserResultDto.failure(List.of("The password in the configuration export is not in a supported format."));
		}
		String passwordHash = bcrypt ? request.passwordHash() : null;
		String legacyPasswordHash = bcrypt ? null : request.legacyPasswordHash();
		if (userStore.find(username).isPresent()) {
			userStore.replaceCredentials(username, passwordHash, legacyPasswordHash);
		} else {
			try {
				userStore.add(new User(username, passwordHash, request.disabled(), null, legacyPasswordHash));
			} catch (IllegalStateException e) {
				userStore.replaceCredentials(username, passwordHash, legacyPasswordHash);
			}
		}
		userStore.setDisabled(username, request.disabled());
		if (request.disabled() || legacy) {
			idpSessionService.endLoginsOf(username);
		}
		return UserResultDto.ok();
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

	/** True if username is already the admin's, or already taken in UserStore by someone other than excludingUsername. */
	private boolean usernameTaken(String username, String excludingUsername) {
		if (username.equals(adminUserStore.load().username())) {
			return true;
		}
		Optional<User> existing = userStore.find(username);
		return existing.isPresent() && !username.equals(excludingUsername);
	}

	private static ResponseEntity<ApiErrorDto> notFound() {
		return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiErrorDto("Unknown user."));
	}
}
