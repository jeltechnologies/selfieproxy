package online.selfieproxy.identityprovider.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.AuthorizationService;
import online.selfieproxy.identityprovider.domain.AuthorizationService.IssuedCode;
import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.Login;
import online.selfieproxy.identityprovider.domain.SigningKeyProvider;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserGroup;
import online.selfieproxy.identityprovider.domain.UserGroupStore;
import online.selfieproxy.identityprovider.domain.UserStore;

/**
 * Standard authorization-code + PKCE exchange (S256 only -- this bundled IdP doesn't support the
 * "plain" code_challenge_method) for the single hardcoded public client, and the refresh_token
 * grant boringproxy uses to check regularly that a login still stands.
 */
@RestController
public class TokenController {

	private static final String CLIENT_ID = "selfieproxy";
	private static final long ID_TOKEN_TTL_SECONDS = 3600;
	private static final SecureRandom RANDOM = new SecureRandom();
	/**
	 * Claims a user attribute never sets, in any casing: boringproxy (Go) reads claim names ignoring case,
	 * so an attribute called Is_Admin could otherwise replace is_admin. The last five aren't used here,
	 * but would make the token invalid or unreadable for a client.
	 */
	private static final Set<String> RESERVED_CLAIMS = Set.of("iss", "sub", "aud", "iat", "exp", "is_admin", "auth_time",
			"name", "preferred_username", "groups", "group_ids",
			"nbf", "nonce", "at_hash", "_claim_names", "_claim_sources");

	private final AuthorizationService authorizationService;
	private final SigningKeyProvider signingKeyProvider;
	private final SsoProperties ssoProperties;
	private final IdpSessionService idpSessionService;
	private final UserStore userStore;
	private final UserGroupStore userGroupStore;

	public TokenController(AuthorizationService authorizationService, SigningKeyProvider signingKeyProvider,
			SsoProperties ssoProperties, IdpSessionService idpSessionService, UserStore userStore,
			UserGroupStore userGroupStore) {
		this.authorizationService = authorizationService;
		this.signingKeyProvider = signingKeyProvider;
		this.ssoProperties = ssoProperties;
		this.idpSessionService = idpSessionService;
		this.userStore = userStore;
		this.userGroupStore = userGroupStore;
	}

	@PostMapping(value = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
	public ResponseEntity<Map<String, Object>> token(
			@RequestParam("grant_type") String grantType,
			@RequestParam(value = "code", required = false) String code,
			@RequestParam(value = "redirect_uri", required = false) String redirectUri,
			@RequestParam(value = "code_verifier", required = false) String codeVerifier,
			@RequestParam(value = "refresh_token", required = false) String refreshToken,
			@RequestParam(value = "client_id", required = false) String clientId) {

		if (clientId != null && !CLIENT_ID.equals(clientId)) {
			return badRequest("invalid_client");
		}
		return switch (grantType) {
			case "authorization_code" -> exchangeCode(code, redirectUri, codeVerifier);
			case "refresh_token" -> refresh(refreshToken);
			default -> badRequest("unsupported_grant_type");
		};
	}

	private ResponseEntity<Map<String, Object>> refresh(String refreshToken) {
		if (refreshToken == null) {
			return badRequest("invalid_request");
		}
		Optional<Login> login = idpSessionService.refresh(refreshToken);
		return login.isPresent() ? tokens(login.get(), refreshToken) : badRequest("invalid_grant");
	}

	private ResponseEntity<Map<String, Object>> exchangeCode(String code, String redirectUri, String codeVerifier) {
		if (code == null || redirectUri == null || codeVerifier == null) {
			return badRequest("invalid_request");
		}
		IssuedCode issued = authorizationService.consumeCode(code);
		if (issued == null) {
			return badRequest("invalid_grant");
		}
		if (!issued.redirectUri().equals(redirectUri)) {
			return badRequest("invalid_grant");
		}
		if (!"S256".equals(issued.codeChallengeMethod())) {
			return badRequest("unsupported_code_challenge_method");
		}
		if (!verifyPkce(codeVerifier, issued.codeChallenge())) {
			return badRequest("invalid_grant");
		}

		return tokens(issued.login(), idpSessionService.issueRefreshToken(issued.login()));
	}

	private ResponseEntity<Map<String, Object>> tokens(Login login, String refreshToken) {
		try {
			Map<String, Object> body = Map.of(
					"access_token", randomToken(),
					"token_type", "Bearer",
					"expires_in", ID_TOKEN_TTL_SECONDS,
					"refresh_token", refreshToken,
					"id_token", mintIdToken(login));
			return ResponseEntity.ok(body);
		} catch (JOSEException e) {
			throw new IllegalStateException("Failed to sign ID token", e);
		}
	}

	private boolean verifyPkce(String codeVerifier, String storedChallenge) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(codeVerifier.getBytes(StandardCharsets.UTF_8));
			String computed = Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
			return computed.equals(storedChallenge);
		} catch (NoSuchAlgorithmException e) {
			return false;
		}
	}

	private String mintIdToken(Login login) throws JOSEException {
		RSAKey rsaKey = signingKeyProvider.getRsaKey();
		Instant now = Instant.now();

		JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder();
		String name = login.username();
		// The admin has no names, email or attributes.
		Optional<User> user = login.admin() ? Optional.empty() : userStore.find(login.username());
		if (user.isPresent()) {
			user.get().attributes().forEach((attribute, value) -> {
				if (!RESERVED_CLAIMS.contains(attribute.toLowerCase(Locale.ROOT))) {
					claims.claim(attribute, value);
				}
			});
			putIfPresent(claims, "email", user.get().email());
			putIfPresent(claims, "given_name", user.get().firstName());
			putIfPresent(claims, "family_name", user.get().lastName());
			String fullName = Stream.of(user.get().firstName(), user.get().lastName())
					.filter(Objects::nonNull).collect(Collectors.joining(" "));
			name = fullName.isEmpty() ? name : fullName;
		}
		Set<String> groupIds = user.map(User::groups).orElse(Set.of());
		List<UserGroup> groups = userGroupStore.list().stream().filter(g -> groupIds.contains(g.id())).toList();
		claims
				.issuer(ssoProperties.issuerUrl())
				.subject(login.username())
				.audience(CLIENT_ID)
				.issueTime(Date.from(now))
				.expirationTime(Date.from(now.plusSeconds(ID_TOKEN_TTL_SECONDS)))
				.claim("name", name)
				.claim("preferred_username", login.username())
				.claim("is_admin", login.admin())
				// group_ids is for boringproxy, groups for any other program.
				.claim("groups", login.admin() ? List.of(UserGroup.ADMINISTRATORS) : groups.stream().map(UserGroup::name).toList())
				.claim("group_ids", groups.stream().map(UserGroup::id).toList())
				.claim("auth_time", login.authenticatedAt().getEpochSecond());

		JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build();
		SignedJWT signedJWT = new SignedJWT(header, claims.build());
		signedJWT.sign(new RSASSASigner(rsaKey));
		return signedJWT.serialize();
	}

	private static void putIfPresent(JWTClaimsSet.Builder claims, String claim, String value) {
		if (value != null) {
			claims.claim(claim, value);
		}
	}

	private static String randomToken() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private ResponseEntity<Map<String, Object>> badRequest(String error) {
		return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", error));
	}
}
