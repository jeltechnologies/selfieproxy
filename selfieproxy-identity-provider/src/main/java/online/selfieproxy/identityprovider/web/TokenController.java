package online.selfieproxy.identityprovider.web;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.domain.AuthorizationService;
import online.selfieproxy.identityprovider.domain.AuthorizationService.IssuedCode;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.IdpSessionService.Refreshed;
import online.selfieproxy.identityprovider.domain.Login;
import online.selfieproxy.identityprovider.domain.Program;
import online.selfieproxy.identityprovider.domain.ProgramAccess;
import online.selfieproxy.identityprovider.domain.ProgramStore;
import online.selfieproxy.identityprovider.domain.ProgramType;
import online.selfieproxy.identityprovider.domain.TokenMinter;

/**
 * The token endpoint: the authorization code exchange with PKCE (S256 only, "plain" is not supported), refresh tokens, and
 * client credentials for a program that logs in as itself.
 *
 * boringproxy, the built-in client, has no secret, must use PKCE, and uses the refresh_token grant to check regularly that a login
 * still stands. It may leave out its client_id. All others are OIDC clients (Program): those with a secret must send it, in an
 * Authorization header or in the form, and the one without must use PKCE. A code or refresh token only works for the program it was issued to.
 */
@RestController
public class TokenController {

	static final List<String> SCOPES = List.of("openid", "profile", "email", "groups", "offline_access");

	private static final Logger log = LoggerFactory.getLogger(TokenController.class);
	private static final SecureRandom RANDOM = new SecureRandom();

	private final AuthorizationService authorizationService;
	private final IdpSessionService idpSessionService;
	private final ProgramStore programStore;
	private final ProgramAccess programAccess;
	private final TokenMinter tokenMinter;
	private final PasswordEncoder passwordEncoder;

	public TokenController(AuthorizationService authorizationService, IdpSessionService idpSessionService,
			ProgramStore programStore, ProgramAccess programAccess, TokenMinter tokenMinter, PasswordEncoder passwordEncoder) {
		this.authorizationService = authorizationService;
		this.idpSessionService = idpSessionService;
		this.programStore = programStore;
		this.programAccess = programAccess;
		this.tokenMinter = tokenMinter;
		this.passwordEncoder = passwordEncoder;
	}

	/** program is null for boringproxy. */
	private record Client(Program program) {
	}

	private record Credentials(String clientId, String secret) {
	}

	@PostMapping(value = {"/token", KeycloakPaths.TOKEN}, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
	public ResponseEntity<Map<String, Object>> token(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestParam(value = "grant_type", required = false) String grantType,
			@RequestParam(value = "code", required = false) String code,
			@RequestParam(value = "redirect_uri", required = false) String redirectUri,
			@RequestParam(value = "code_verifier", required = false) String codeVerifier,
			@RequestParam(value = "refresh_token", required = false) String refreshToken,
			@RequestParam(value = "client_id", required = false) String clientId,
			@RequestParam(value = "client_secret", required = false) String clientSecret) {

		Optional<Client> client = authenticate(authorization, clientId, clientSecret);
		if (client.isEmpty()) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
					.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"Selfie Proxy\"")
					.cacheControl(CacheControl.noStore())
					.body(Map.of("error", "invalid_client"));
		}
		Program program = client.get().program();
		return switch (grantType) {
			case "authorization_code" -> exchangeCode(program, code, redirectUri, codeVerifier);
			case "refresh_token" -> refresh(program, refreshToken);
			case "client_credentials" -> program != null && program.mayLogInAsItself()
					? answer(tokenMinter.serviceAccessToken(program), TokenMinter.ACCESS_TOKEN_TTL_SECONDS, Map.of())
					: refused(program, "unauthorized_client", "client credentials are not allowed for this client");
			case null -> refused(program, "invalid_request", "there is no grant_type");
			default -> refused(program, "unsupported_grant_type", "grant_type " + LogText.of(grantType));
		};
	}

	/** Empty if this isn't a known client or its secret is wrong. */
	private Optional<Client> authenticate(String authorization, String formClientId, String formSecret) {
		Credentials credentials = new Credentials(formClientId, formSecret);
		if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
			credentials = basic(authorization.substring(6).trim());
			if (credentials == null || (formClientId != null && !formClientId.equals(credentials.clientId()))) {
				log.warn("Token request refused: the Authorization header can't be read or is for another client ID than {}", LogText.of(formClientId));
				return Optional.empty();
			}
		}
		if (credentials.clientId() == null || credentials.clientId().equals(Program.BORINGPROXY_CLIENT_ID)) {
			return Optional.of(new Client(null));
		}
		String secret = credentials.secret();
		Optional<Program> program = programStore.findByClientId(credentials.clientId());
		if (program.isEmpty() || (program.get().type().hasSecret() && !secretMatches(secret, program.get()))) {
			log.warn("Token request of client {} refused: {}", LogText.of(credentials.clientId()), program.isEmpty() ? "unknown client ID"
					: secret == null || secret.isEmpty() ? "there is no client secret" : "wrong client secret");
			return Optional.empty();
		}
		return program.map(Client::new);
	}

	private boolean secretMatches(String secret, Program program) {
		return secret != null && secret.getBytes(StandardCharsets.UTF_8).length <= 72
				&& passwordEncoder.matches(secret, program.secretHash());
	}

	/** Both parts are form-encoded inside the header (RFC 6749, 2.3.1). */
	private static Credentials basic(String encoded) {
		try {
			String text = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
			int colon = text.indexOf(':');
			return colon < 0 ? null : new Credentials(URLDecoder.decode(text.substring(0, colon), StandardCharsets.UTF_8),
					URLDecoder.decode(text.substring(colon + 1), StandardCharsets.UTF_8));
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private ResponseEntity<Map<String, Object>> refresh(Program program, String refreshToken) {
		if (refreshToken == null) {
			return refused(program, "invalid_request", "there is no refresh_token");
		}
		if (program == null) {
			Optional<Login> login = idpSessionService.refresh(refreshToken);
			return login.isPresent() ? boringproxyTokens(login.get(), refreshToken) : badRequest("invalid_grant");
		}
		String unwrapped = tokenMinter.unwrapRefreshToken(refreshToken);
		Optional<Refreshed> refreshed = idpSessionService.refresh(unwrapped, program.id(),
				login -> programAccess.mayUse(login, program), program.type() == ProgramType.BROWSER);
		if (refreshed.isEmpty()) {
			return badRequest("invalid_grant");
		}
		Login login = refreshed.get().login();
		String scope = refreshed.get().scope();
		String next = refreshed.get().refreshToken().equals(unwrapped) ? refreshToken : wrapped(program, login, scope, refreshed.get().refreshToken());
		return programTokens(program, login, next, scope, null);
	}

	private ResponseEntity<Map<String, Object>> exchangeCode(Program program, String code, String redirectUri, String codeVerifier) {
		if (code == null || redirectUri == null) {
			return refused(program, "invalid_request", code == null ? "there is no code" : "there is no redirect_uri");
		}
		IssuedCode issued = authorizationService.consumeCode(code);
		if (issued == null) {
			return refused(program, "invalid_grant", "the code is unknown, expired or already used");
		}
		if (!issued.request().redirectUri().equals(redirectUri)) {
			return refused(program, "invalid_grant", "redirect_uri " + LogText.of(redirectUri) + " is not the one of the login, "
					+ LogText.of(issued.request().redirectUri()));
		}
		if (!Objects.equals(issued.request().programId(), program == null ? null : program.id())) {
			return refused(program, "invalid_grant", "the code is for another client");
		}
		// Neither may be there without the other: a verifier for a request that had no challenge means someone took the challenge out.
		String challenge = issued.request().codeChallenge();
		if (challenge == null ? codeVerifier != null : codeVerifier == null || !verifyPkce(codeVerifier, challenge)) {
			return refused(program, "invalid_grant", "the code_verifier doesn't match the code_challenge of the login");
		}
		Login login = issued.login();
		if (program == null) {
			return boringproxyTokens(login, idpSessionService.issueRefreshToken(login, null, null));
		}
		if (!programAccess.mayUse(login, program)) {
			return refused(program, "invalid_grant", "user " + login.username() + " has no access");
		}
		String scope = scope(issued.request().scope());
		log.info("Client {} got the tokens of user {}, scope '{}'", program.clientId(), login.username(), scope);
		return programTokens(program, login, wrapped(program, login, scope, idpSessionService.issueRefreshToken(login, program.id(), scope)), scope, issued.request().nonce());
	}

	private String wrapped(Program program, Login login, String scope, String refreshToken) {
		return tokenMinter.wrapRefreshToken(program, login, scope, refreshToken, idpSessionService.maximumEnd(login));
	}

	/** Its access token is never used, so it means nothing. */
	private ResponseEntity<Map<String, Object>> boringproxyTokens(Login login, String refreshToken) {
		return answer(randomToken(), TokenMinter.ID_TOKEN_TTL_SECONDS,
				Map.of("refresh_token", refreshToken, "id_token", tokenMinter.boringproxyIdToken(login)));
	}

	private ResponseEntity<Map<String, Object>> programTokens(Program program, Login login, String refreshToken, String scope, String nonce) {
		Map<String, Object> more = new LinkedHashMap<>();
		more.put("refresh_token", refreshToken);
		more.put("scope", scope);
		// Not in the standard, but Keycloak sends these and software written for it can depend on them.
		more.put("refresh_expires_in", idpSessionService.secondsLeft(login));
		more.put("session_state", login.id());
		more.put("not-before-policy", 0);
		if (Arrays.asList(scope.split(" ")).contains("openid")) {
			more.put("id_token", tokenMinter.idToken(program, login, nonce));
		}
		return answer(tokenMinter.accessToken(program, login, scope), TokenMinter.ACCESS_TOKEN_TTL_SECONDS, more);
	}

	private static ResponseEntity<Map<String, Object>> answer(String accessToken, long expiresIn, Map<String, Object> more) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("access_token", accessToken);
		body.put("token_type", "Bearer");
		body.put("expires_in", expiresIn);
		body.putAll(more);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
	}

	/** The requested ones that exist. */
	private static String scope(String requested) {
		return requested == null ? "" : Arrays.stream(requested.split(" ")).filter(SCOPES::contains).distinct().collect(Collectors.joining(" "));
	}

	private static boolean verifyPkce(String codeVerifier, String storedChallenge) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(codeVerifier.getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(hash).equals(storedChallenge);
		} catch (NoSuchAlgorithmException e) {
			return false;
		}
	}

	private static String randomToken() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static ResponseEntity<Map<String, Object>> refused(Program program, String error, String reason) {
		log.warn("Token request of client {} refused: {}", program == null ? Program.BORINGPROXY_CLIENT_ID : program.clientId(), reason);
		return badRequest(error);
	}

	private static ResponseEntity<Map<String, Object>> badRequest(String error) {
		return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(Map.of("error", error));
	}
}
