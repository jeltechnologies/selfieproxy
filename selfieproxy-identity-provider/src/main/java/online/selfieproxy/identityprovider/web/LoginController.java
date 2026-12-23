package online.selfieproxy.identityprovider.web;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.AdminUser;
import online.selfieproxy.identityprovider.domain.AdminUserStore;
import online.selfieproxy.identityprovider.domain.AuthorizationService;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.LegacyPasswordVerifier;
import online.selfieproxy.identityprovider.domain.LoginAttemptTracker;
import online.selfieproxy.identityprovider.domain.LoginPageView;
import online.selfieproxy.identityprovider.domain.LoginPages;
import online.selfieproxy.identityprovider.domain.LoginText;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserStore;

/**
 * Selfie Proxy's own end-user login: the admin's credentials are checked
 * first, against the persisted AdminUser record in AdminUserStore (itself
 * seeded once from ADMIN_PORTAL_USERNAME/ADMIN_PORTAL_BOOTSTRAP_PASSWORD on
 * first boot -- see AdminAuthProperties); if that fails, a regular User
 * (UserStore) with the same credentials is tried before giving up. A
 * successful admin login with AdminUser.mustChangePassword() still set is
 * redirected into ChangePasswordController instead of being authorized,
 * given a pending authorization request (authz_id, see
 * AuthorizationService) to complete instead of a servlet session -- regular
 * Users have no such forced-change flow, since only an admin operator (via
 * selfieproxy-portal's Users page, which manages User/AdminUser records
 * through InternalUsersController) ever sets their password. A successful login of either
 * kind also starts this IdP's own login session (IdpSessionService), so any
 * other single-sign-on-protected domain's authorization round trip is silent from here
 * on -- but boringproxy's HandleCallback still re-checks the ID token's
 * is_admin claim on every fresh domain hop, so a regular User's silent
 * re-auth into the portal domain is rejected there, not here.
 *
 * A User can type either their username or their email, the admin only the username.
 *
 * Every failed attempt is recorded in LoginAttemptTracker, which backs off
 * (not locks out) further attempts for that username -- see its own doc
 * comment for why a hard lockout isn't used here.
 *
 * A User imported from Keycloak (User.legacyPasswordHash, see LegacyMigrationImporter) is checked
 * with LegacyPasswordVerifier instead; the first successful login replaces that hash with bcrypt,
 * and the session is started with the new bcrypt hash so it matches the store.
 */
@Controller
public class LoginController {

	private final AuthorizationService authorizationService;
	private final AdminUserStore adminUserStore;
	private final UserStore userStore;
	private final PasswordEncoder passwordEncoder;
	private final IdpSessionService idpSessionService;
	private final LoginAttemptTracker loginAttemptTracker;
	private final SsoProperties ssoProperties;
	private final LegacyPasswordVerifier legacyPasswordVerifier;
	private final LoginPages loginPages;

	public LoginController(AuthorizationService authorizationService, AdminUserStore adminUserStore,
			UserStore userStore, PasswordEncoder passwordEncoder, IdpSessionService idpSessionService,
			LoginAttemptTracker loginAttemptTracker, SsoProperties ssoProperties,
			LegacyPasswordVerifier legacyPasswordVerifier, LoginPages loginPages) {
		this.authorizationService = authorizationService;
		this.adminUserStore = adminUserStore;
		this.userStore = userStore;
		this.passwordEncoder = passwordEncoder;
		this.idpSessionService = idpSessionService;
		this.loginAttemptTracker = loginAttemptTracker;
		this.ssoProperties = ssoProperties;
		this.legacyPasswordVerifier = legacyPasswordVerifier;
		this.loginPages = loginPages;
	}

	@GetMapping("/login")
	public String loginPage(@RequestParam("authz_id") String authzId, Model model, HttpServletRequest request,
			HttpServletResponse response) throws IOException {
		if (authorizationService.get(authzId) == null) {
			response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Unknown or expired authorization request.");
			return null;
		}
		return loginForm(authzId, false, text -> null, model, request);
	}

	private String loginForm(String authzId, boolean rememberMe, Function<LoginText, String> error, Model model,
			HttpServletRequest request) {
		model.addAttribute("authzId", authzId);
		LoginPageView loginPage = loginPages.forAuthorization(authorizationService.get(authzId), request.getHeader(HttpHeaders.ACCEPT_LANGUAGE));
		model.addAttribute("loginPage", loginPage);
		model.addAttribute("rememberMeOffered", ssoProperties.rememberMeDays() > 0);
		model.addAttribute("rememberMe", rememberMe);
		model.addAttribute("error", error.apply(loginPage.text()));
		return "login";
	}

	@PostMapping("/login")
	public String login(@RequestParam("username") String login, @RequestParam String password,
			@RequestParam("authz_id") String authzId,
			@RequestParam(value = "remember_me", defaultValue = "false") boolean rememberMe, Model model,
			HttpServletRequest request, HttpServletResponse response) throws IOException {
		if (authorizationService.get(authzId) == null) {
			response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Unknown or expired authorization request.");
			return null;
		}

		AdminUser adminUser = adminUserStore.load();
		boolean adminUsername = login.equals(adminUser.username());
		Optional<User> user = adminUsername ? Optional.empty() : userStore.findByLogin(login);
		// Always the stored username from here on, so that attempts by username and by email count together.
		String username = user.map(User::username).orElse(login);

		if (loginAttemptTracker.secondsUntilNextAttempt(username) > 0) {
			return loginForm(authzId, rememberMe, LoginText::tooManyAttempts, model, request);
		}

		if (adminUsername && passwordEncoder.matches(password, adminUser.passwordHash())) {
			loginAttemptTracker.recordSuccess(username);
			if (adminUser.mustChangePassword()) {
				return "redirect:/change-password?authz_id=" + authzId + "&remember_me=" + rememberMe;
			}
			authorizationService.markAuthenticated(authzId,
					idpSessionService.startSession(request, response, username, true, adminUser.passwordHash(), rememberMe));
			return "redirect:/authorize?authz_id=" + authzId;
		}

		if (user.isPresent() && passwordMatches(password, user.get())) {
			loginAttemptTracker.recordSuccess(username);
			if (user.get().disabled()) {
				return loginForm(authzId, rememberMe, LoginText::accountDisabled, model, request);
			}
			String passwordHash = user.get().passwordHash();
			if (user.get().hasLegacyPassword()) {
				Optional<String> migrated = userStore.migrateLegacyToBcrypt(username, passwordEncoder.encode(password));
				if (migrated.isEmpty()) {
					return loginForm(authzId, rememberMe, LoginText::invalidLogin, model, request);
				}
				passwordHash = migrated.get();
			}
			authorizationService.markAuthenticated(authzId,
					idpSessionService.startSession(request, response, username, false, passwordHash, rememberMe));
			return "redirect:/authorize?authz_id=" + authzId;
		}

		loginAttemptTracker.recordFailure(username);
		return loginForm(authzId, rememberMe, LoginText::invalidLogin, model, request);
	}

	private boolean passwordMatches(String password, User user) {
		if (user.hasLegacyPassword()) {
			return legacyPasswordVerifier.matches(password, user.legacyPasswordHash());
		}
		return user.passwordHash() != null && passwordEncoder.matches(password, user.passwordHash());
	}
}
