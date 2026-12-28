package online.selfieproxy.identityprovider.web;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.AuthorizationService;
import online.selfieproxy.identityprovider.domain.AuthorizationService.PendingAuthorization;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.Login;
import online.selfieproxy.identityprovider.domain.LoginPages;
import online.selfieproxy.identityprovider.domain.Program;
import online.selfieproxy.identityprovider.domain.ProgramAccess;
import online.selfieproxy.identityprovider.domain.ProgramStore;
import online.selfieproxy.identityprovider.domain.ProgramType;

/**
 * The authorization endpoint, for boringproxy and for OIDC clients (Program). An unknown client_id or a redirect_uri that isn't
 * allowed for it is a flat 400 -- never a redirect, since the redirect_uri itself isn't trusted yet. Any later problem is reported to a
 * OIDC client by redirecting back to it.
 *
 * This endpoint is shared by every single-sign-on-protected domain's round trip
 * (portal and every exposed server alike) and every OIDC client, so it's also where single sign-on
 * actually happens: authorize checks IdpSessionService for an existing IdP
 * login session before falling back to the login form -- if the browser
 * already proved its identity for any other domain, the request completes
 * silently with a fresh code instead of re-prompting. The exceptions are requests of an OIDC client
 * with OIDC's max_age (a password entered longer ago than that shows the login form again), prompt=login (always shows it)
 * and prompt=none (never shows it).
 *
 * boringproxy checks itself whether a user may open a server. For an OIDC client that happens here (ProgramAccess).
 *
 * login_domain and login_exception are boringproxy's own additions: the domain being opened and
 * the authentication exception on it that applies, if any. They decide the login page shown
 * (LoginPages) and nothing else, so they need no validation.
 */
@Controller
public class AuthorizeController {

	private static final Logger log = LoggerFactory.getLogger(AuthorizeController.class);

	private final SsoProperties properties;
	private final AuthorizationService authorizationService;
	private final IdpSessionService idpSessionService;
	private final ProgramStore programStore;
	private final ProgramAccess programAccess;
	private final LoginPages loginPages;

	public AuthorizeController(SsoProperties properties, AuthorizationService authorizationService, IdpSessionService idpSessionService,
			ProgramStore programStore, ProgramAccess programAccess, LoginPages loginPages) {
		this.properties = properties;
		this.authorizationService = authorizationService;
		this.idpSessionService = idpSessionService;
		this.programStore = programStore;
		this.programAccess = programAccess;
		this.loginPages = loginPages;
	}

	@RequestMapping(value = {"/authorize", KeycloakPaths.AUTHORIZE}, method = {RequestMethod.GET, RequestMethod.POST})
	public String authorize(
			@RequestParam(value = "response_type", required = false) String responseType,
			@RequestParam(value = "response_mode", required = false) String responseMode,
			@RequestParam(value = "client_id", required = false) String clientId,
			@RequestParam(value = "redirect_uri", required = false) String redirectUri,
			@RequestParam(value = "state", required = false) String state,
			@RequestParam(value = "nonce", required = false) String nonce,
			@RequestParam(value = "scope", required = false) String scope,
			@RequestParam(value = "prompt", defaultValue = "") String prompt,
			@RequestParam(value = "request", required = false) String requestObject,
			@RequestParam(value = "request_uri", required = false) String requestUri,
			@RequestParam(value = "code_challenge", required = false) String codeChallenge,
			@RequestParam(value = "code_challenge_method", required = false) String codeChallengeMethod,
			@RequestParam(value = "max_age", required = false) Long maxAge,
			@RequestParam(value = "login_domain", required = false) String loginDomain,
			@RequestParam(value = "login_exception", required = false) String loginException,
			@RequestParam(value = "authz_id", required = false) String authzId,
			Model model, HttpServletRequest request, HttpServletResponse response) throws IOException {

		if (authzId != null) {
			return continuePending(authzId, model, request, response);
		}

		boolean boringproxy = Program.BORINGPROXY_CLIENT_ID.equals(clientId);
		Program program = boringproxy || clientId == null ? null
				: programStore.findByClientId(clientId).filter(found -> found.type().hasUsers()).orElse(null);
		boolean redirectAllowed = redirectUri != null
				&& (boringproxy ? redirectUri.equals(properties.clientRedirectUri()) : program != null && program.allowsRedirectTo(redirectUri));
		if (!redirectAllowed) {
			log.warn("Login for client {} refused: {}", LogText.of(clientId), boringproxy || program != null
					? "redirect URI " + LogText.of(redirectUri) + " is not allowed for this client" : "unknown client ID, or a client without users");
			response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Unknown client_id or redirect_uri.");
			return null;
		}

		List<String> prompts = Arrays.asList(prompt.split(" "));
		String error = null;
		if (requestObject != null) {
			error = "request_not_supported";
		} else if (requestUri != null) {
			error = "request_uri_not_supported";
		} else if (!"code".equals(responseType)) {
			error = responseType == null ? "invalid_request" : "unsupported_response_type";
		} else if (responseMode != null && !responseMode.equals("query")) {
			error = "invalid_request";
		} else if (codeChallenge == null || codeChallenge.isBlank()
				? boringproxy || program.type() == ProgramType.BROWSER || codeChallengeMethod != null
				: !"S256".equals(codeChallengeMethod)) {
			error = "invalid_request";
		} else if (prompts.contains("none") && prompts.size() > 1) {
			error = "invalid_request";
		}
		if (error != null) {
			if (boringproxy) {
				response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Unsupported authorization request.");
				return null;
			}
			return redirectWithError(redirectUri, error, state);
		}

		PendingAuthorization pending = new PendingAuthorization(boringproxy ? null : program.id(), redirectUri,
				codeChallenge == null || codeChallenge.isBlank() ? null : codeChallenge, state, nonce, scope, loginDomain, loginException, null);
		Optional<Login> login = prompts.contains("login") || prompts.contains("select_account") ? Optional.empty()
				: idpSessionService.validate(request, maxAge);
		if (prompts.contains("none")) {
			if (login.isEmpty()) {
				return redirectWithError(redirectUri, "login_required", state);
			}
			if (!boringproxy && !programAccess.mayUse(login.get(), program)) {
				return redirectWithError(redirectUri, "access_denied", state);
			}
		}
		String newAuthzId = authorizationService.start(pending);
		if (login.isPresent()) {
			authorizationService.markAuthenticated(newAuthzId, login.get());
			return continuePending(newAuthzId, model, request, response);
		}
		return "redirect:/login?authz_id=" + newAuthzId;
	}

	private String continuePending(String authzId, Model model, HttpServletRequest request, HttpServletResponse response) throws IOException {
		PendingAuthorization pending = authorizationService.get(authzId);
		if (pending == null) {
			return unknownRequest(response);
		}
		if (!pending.authenticated()) {
			return "redirect:/login?authz_id=" + authzId;
		}
		if (pending.programId() != null) {
			Optional<Program> program = programStore.find(pending.programId());
			if (program.isEmpty()) {
				return unknownRequest(response);
			}
			if (!programAccess.mayUse(pending.login(), program.get())) {
				// The login page can be used again for the same request, by someone else.
				response.setStatus(HttpServletResponse.SC_FORBIDDEN);
				model.addAttribute("authzId", authzId);
				model.addAttribute("username", pending.login().username());
				model.addAttribute("loginPage", loginPages.forProgram(pending.programId(), request.getHeader(HttpHeaders.ACCEPT_LANGUAGE)));
				return "no-access";
			}
		}

		String code = authorizationService.issueCode(authzId);
		if (code == null) {
			return unknownRequest(response);
		}
		String state = pending.state() == null && pending.programId() == null ? "" : pending.state();
		String location = redirect(pending.redirectUri(), "code", code, state);
		// As Keycloak does. The same value as sid in the tokens.
		return pending.programId() == null ? location
				: location + "&session_state=" + URLEncoder.encode(pending.login().id(), StandardCharsets.UTF_8);
	}

	private static String unknownRequest(HttpServletResponse response) throws IOException {
		response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Unknown or expired authorization request.");
		return null;
	}

	private static String redirectWithError(String redirectUri, String error, String state) {
		return redirect(redirectUri, "error", error, state);
	}

	private static String redirect(String redirectUri, String name, String value, String state) {
		return "redirect:" + redirectUri + (redirectUri.contains("?") ? "&" : "?")
				+ name + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)
				+ (state == null ? "" : "&state=" + URLEncoder.encode(state, StandardCharsets.UTF_8));
	}
}
