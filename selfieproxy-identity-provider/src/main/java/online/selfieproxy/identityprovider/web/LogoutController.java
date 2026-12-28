package online.selfieproxy.identityprovider.web;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import com.nimbusds.jwt.JWTClaimsSet;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.LoginPages;
import online.selfieproxy.identityprovider.domain.Program;
import online.selfieproxy.identityprovider.domain.ProgramStore;
import online.selfieproxy.identityprovider.domain.TokenMinter;

/**
 * Landing page boringproxy's /oidc/logout redirects to after clearing its
 * per-domain single sign on cookie. This is also where this IdP's own login session
 * (IdpSessionService) is ended -- every domain's /oidc/logout funnels here,
 * so it's the natural single choke point to tell the IdP "this user signed
 * out," ensuring a still-open second server can't silently resurrect the login
 * via a leftover IdP session on its next authorization round trip.
 */
@Controller
public class LogoutController {

	private final IdpSessionService idpSessionService;
	private final SsoProperties properties;
	private final LoginPages loginPages;
	private final ProgramStore programStore;
	private final TokenMinter tokenMinter;

	public LogoutController(IdpSessionService idpSessionService, SsoProperties properties, LoginPages loginPages,
			ProgramStore programStore, TokenMinter tokenMinter) {
		this.idpSessionService = idpSessionService;
		this.properties = properties;
		this.loginPages = loginPages;
		this.programStore = programStore;
		this.tokenMinter = tokenMinter;
	}

	@GetMapping("/logged-out")
	public String loggedOut(@RequestParam(value = "return_to", required = false) String returnTo, Model model,
			HttpServletRequest request, HttpServletResponse response) {
		idpSessionService.invalidate(request, response);
		model.addAttribute("returnTo", sanitizeReturnTo(returnTo));
		model.addAttribute("loginPage", loginPages.forDomain(host(returnTo), request.getHeader(HttpHeaders.ACCEPT_LANGUAGE)));
		return "logged-out";
	}

	/**
	 * OIDC's RP-initiated logout, for OIDC clients. The program is known by the ID token it sends or its client_id, and
	 * the browser only goes back to an address allowed for that program. The ID token also says which login to end, which
	 * is needed when the browser doesn't send this site's cookie along.
	 */
	@RequestMapping(value = {"/logout", KeycloakPaths.LOGOUT}, method = {RequestMethod.GET, RequestMethod.POST})
	public String logout(@RequestParam(value = "id_token_hint", required = false) String idTokenHint,
			@RequestParam(value = "client_id", required = false) String clientId,
			@RequestParam(value = "post_logout_redirect_uri", required = false) String postLogoutRedirectUri,
			@RequestParam(value = "state", required = false) String state, Model model,
			HttpServletRequest request, HttpServletResponse response) {
		Optional<JWTClaimsSet> hint = idTokenHint == null ? Optional.empty() : tokenMinter.verifyIdTokenHint(idTokenHint);
		String hintClientId = hint.map(claims -> claims.getAudience().getFirst()).orElse(null);
		String programClientId = clientId != null ? clientId : hintClientId;
		Optional<Program> program = programClientId == null || (hintClientId != null && !hintClientId.equals(programClientId))
				? Optional.empty() : programStore.findByClientId(programClientId);

		if (hint.isPresent() && hint.get().getClaim("sid") instanceof String loginId) {
			idpSessionService.end(loginId);
		}
		idpSessionService.invalidate(request, response);

		if (postLogoutRedirectUri != null && program.isPresent() && program.get().allowsRedirectAfterLogoutTo(postLogoutRedirectUri)) {
			return "redirect:" + postLogoutRedirectUri + (state == null ? ""
					: (postLogoutRedirectUri.contains("?") ? "&" : "?") + "state=" + URLEncoder.encode(state, StandardCharsets.UTF_8));
		}
		String acceptLanguage = request.getHeader(HttpHeaders.ACCEPT_LANGUAGE);
		model.addAttribute("loginPage", program.map(p -> loginPages.forProgram(p.id(), acceptLanguage))
				.orElseGet(() -> loginPages.forDomain(null, acceptLanguage)));
		return "logged-out";
	}

	/** Not limited to primaryDomain like sanitizeReturnTo: it only selects one of the admin's login pages, never a link. */
	private static String host(String returnTo) {
		try {
			return returnTo == null ? null : new URI(returnTo).getHost();
		} catch (URISyntaxException e) {
			return null;
		}
	}

	/**
	 * This endpoint is public and unauthenticated, so return_to is entirely
	 * attacker-controlled -- anyone can link straight to
	 * https://<auth-domain>/logged-out?return_to=https://evil.example and get
	 * a trusted-looking selfieproxy page with a "Log in again" button that
	 * actually leads offsite. Only an https URL whose host is this
	 * deployment's own primaryDomain (or a subdomain of it -- covers the
	 * portal/proxylistener/auth domains and every default-case exposed
	 * server/Local Website) is allowed through; anything else, including a
	 * registered secondary/custom domain outside primaryDomain, is dropped
	 * rather than shown, matching the template's existing
	 * th:if="${returnTo != null}" fallback (no button).
	 */
	private String sanitizeReturnTo(String returnTo) {
		String primaryDomain = properties.primaryDomain();
		if (returnTo == null || primaryDomain == null || primaryDomain.isBlank()) {
			return null;
		}
		URI uri;
		try {
			uri = new URI(returnTo);
		} catch (URISyntaxException e) {
			return null;
		}
		String host = uri.getHost();
		if (host == null || !"https".equalsIgnoreCase(uri.getScheme())) {
			return null;
		}
		String lowerHost = host.toLowerCase(Locale.ROOT);
		String lowerPrimaryDomain = primaryDomain.toLowerCase(Locale.ROOT);
		if (!lowerHost.equals(lowerPrimaryDomain) && !lowerHost.endsWith("." + lowerPrimaryDomain)) {
			return null;
		}
		return returnTo;
	}
}
