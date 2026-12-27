package online.selfieproxy.identityprovider.domain;

import java.text.ParseException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import online.selfieproxy.identityprovider.config.SsoProperties;

/**
 * Makes and checks the signed tokens. boringproxy only gets an ID token, with the username as sub. An OIDC client gets an ID token
 * and an access token, with User.id as sub. The claim typ tells those two apart, as in Keycloak, since they can have the same audience.
 */
@Component
public class TokenMinter {

	public static final long ID_TOKEN_TTL_SECONDS = 3600;
	/** Short, since an access token can't be taken back. */
	public static final long ACCESS_TOKEN_TTL_SECONDS = 300;

	private static final String TYPE_ID = "ID";
	private static final String TYPE_ACCESS = "Bearer";
	private static final String TYPE_REFRESH = "Refresh";
	/** The ids of the programs a token is for, for boringproxy: who gets in at a server with an OIDC client. It only knows the ids. */
	private static final String PROGRAMS_CLAIM = "selfieproxy_clients";

	/**
	 * Claims a user attribute never sets, in any casing: boringproxy (Go) reads claim names ignoring case,
	 * so an attribute called Is_Admin could otherwise replace is_admin. client_id would make a user look like a
	 * program that logged in as itself. Some aren't used here, but would make the token invalid or unreadable for a client.
	 */
	private static final Set<String> RESERVED_CLAIMS = Set.of("iss", "sub", "aud", "iat", "exp", "is_admin", "auth_time",
			"name", "preferred_username", "groups", "group_ids", "email", "email_verified", "given_name", "family_name",
			"nbf", "nonce", "at_hash", "_claim_names", "_claim_sources", "azp", "client_id", "typ", "scope", "scp", "jti", "sid",
			"realm_access", "resource_access", "acr", "amr", "cnf", PROGRAMS_CLAIM);

	private final SigningKeyProvider signingKeyProvider;
	private final SsoProperties ssoProperties;
	private final UserStore userStore;
	private final AdminUserStore adminUserStore;
	private final UserGroupStore userGroupStore;
	private final ProgramStore programStore;
	private final ProgramAccess programAccess;

	public TokenMinter(SigningKeyProvider signingKeyProvider, SsoProperties ssoProperties, UserStore userStore,
			AdminUserStore adminUserStore, UserGroupStore userGroupStore, ProgramStore programStore, ProgramAccess programAccess) {
		this.signingKeyProvider = signingKeyProvider;
		this.ssoProperties = ssoProperties;
		this.userStore = userStore;
		this.adminUserStore = adminUserStore;
		this.userGroupStore = userGroupStore;
		this.programStore = programStore;
		this.programAccess = programAccess;
	}

	public String boringproxyIdToken(Login login) {
		// The admin has no names, email or attributes.
		Optional<User> user = login.admin() ? Optional.empty() : userStore.find(login.username());
		JWTClaimsSet.Builder claims = builder(profile(login.username(), login.admin(), user), ID_TOKEN_TTL_SECONDS)
				.subject(login.username())
				.audience(Program.BORINGPROXY_CLIENT_ID)
				.claim("is_admin", login.admin())
				.claim("group_ids", groups(user).stream().map(UserGroup::id).toList())
				.claim(PROGRAMS_CLAIM, programStore.list().stream().filter(program -> programAccess.mayUse(login, program)).map(Program::id).toList())
				.claim("auth_time", login.authenticatedAt().getEpochSecond());
		return sign(claims);
	}

	/** nonce: as in the authorization request, null if it had none and after a refresh. */
	public String idToken(Program program, Login login, String nonce) {
		return sign(user(login, ACCESS_TOKEN_TTL_SECONDS)
				.audience(program.clientId())
				.claim("azp", program.clientId())
				.claim("typ", TYPE_ID)
				.claim("nonce", nonce)
				.claim("sid", login.id())
				.claim("auth_time", login.authenticatedAt().getEpochSecond()));
	}

	public String accessToken(Program program, Login login, String scope) {
		return sign(user(login, ACCESS_TOKEN_TTL_SECONDS)
				.audience(program.clientId())
				.claim(PROGRAMS_CLAIM, List.of(program.id()))
				.claim("azp", program.clientId())
				.claim("typ", TYPE_ACCESS)
				.claim("jti", UUID.randomUUID().toString())
				.claim("scope", scope)
				.claim("sid", login.id())
				.claim("auth_time", login.authenticatedAt().getEpochSecond()));
	}

	/**
	 * A refresh token of IdpSessionService in the form of a JWT, as Keycloak's is: the standard says that a program shouldn't look
	 * inside, but some do. Its audience is this identity provider, so that nothing else accepts it.
	 */
	public String wrapRefreshToken(Program program, Login login, String scope, String refreshToken, Instant expiresAt) {
		return sign(builder(Map.of(), 0)
				.expirationTime(Date.from(expiresAt))
				.subject(subject(login, login.admin() ? Optional.empty() : userStore.find(login.username())))
				.audience(ssoProperties.issuerUrl())
				.claim("azp", program.clientId())
				.claim("typ", TYPE_REFRESH)
				.claim("jti", refreshToken)
				.claim("scope", scope)
				.claim("sid", login.id()));
	}

	/** What is inside, or the given text itself if it isn't one of these: those made before 2026-12-28 aren't. */
	public String unwrapRefreshToken(String refreshToken) {
		return verify(refreshToken).filter(claims -> TYPE_REFRESH.equals(claims.getClaim("typ")))
				.map(JWTClaimsSet::getJWTID).orElse(refreshToken);
	}

	/** For a program that logs in as itself. client_id is only in these: Camunda takes it as the sign that there is no user. */
	public String serviceAccessToken(Program program) {
		String subject = "service-account-" + program.clientId();
		List<Program> audiences = serviceAudiences(program);
		return sign(builder(Map.of("preferred_username", subject), ACCESS_TOKEN_TTL_SECONDS)
				.subject(subject)
				.audience(audiences.stream().map(Program::clientId).toList())
				.claim(PROGRAMS_CLAIM, audiences.stream().map(Program::id).toList())
				.claim("azp", program.clientId())
				.claim("client_id", program.clientId())
				.claim("typ", TYPE_ACCESS)
				.claim("jti", UUID.randomUUID().toString()));
	}

	/** What /userinfo answers for an access token: the user as they are now. Empty if it isn't a valid access token of a user. */
	public Optional<Map<String, Object>> userInfo(String accessToken) {
		Optional<JWTClaimsSet> claims = verify(accessToken);
		Instant now = Instant.now();
		if (claims.isEmpty() || !TYPE_ACCESS.equals(claims.get().getClaim("typ")) || claims.get().getExpirationTime() == null
				|| !now.isBefore(claims.get().getExpirationTime().toInstant())) {
			return Optional.empty();
		}
		String subject = claims.get().getSubject();
		AdminUser admin = adminUserStore.load();
		Optional<User> user = userStore.findById(subject).filter(u -> !u.disabled());
		boolean isAdmin = admin.id().equals(subject);
		if (!isAdmin && user.isEmpty()) {
			return Optional.empty();
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("sub", subject);
		result.putAll(programProfile(isAdmin ? admin.username() : user.get().username(), isAdmin, isAdmin ? Optional.empty() : user));
		return Optional.of(result);
	}

	/** The claims of an ID token made here, also when it has expired: a program may log out long after it got one. */
	public Optional<JWTClaimsSet> verifyIdTokenHint(String idToken) {
		return verify(idToken).filter(claims -> TYPE_ID.equals(claims.getClaim("typ")));
	}

	private Optional<JWTClaimsSet> verify(String token) {
		try {
			SignedJWT jwt = SignedJWT.parse(token);
			if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
					|| !jwt.verify(new RSASSAVerifier(signingKeyProvider.getRsaKey().toRSAPublicKey()))
					|| !ssoProperties.issuerUrl().equals(jwt.getJWTClaimsSet().getIssuer())) {
				return Optional.empty();
			}
			return Optional.of(jwt.getJWTClaimsSet());
		} catch (ParseException | JOSEException e) {
			return Optional.empty();
		}
	}

	/**
	 * Itself first, then every other program: logging in as itself is only useful to call others. A token of a user never has these,
	 * since software can expect one audience there.
	 */
	private List<Program> serviceAudiences(Program program) {
		List<Program> result = new ArrayList<>();
		result.add(program);
		programStore.list().stream().filter(other -> !other.id().equals(program.id())).forEach(result::add);
		return result;
	}

	private JWTClaimsSet.Builder user(Login login, long ttlSeconds) {
		Optional<User> user = login.admin() ? Optional.empty() : userStore.find(login.username());
		return builder(programProfile(login.username(), login.admin(), user), ttlSeconds).subject(subject(login, user));
	}

	private String subject(Login login, Optional<User> user) {
		return login.admin() ? adminUserStore.load().id()
				: user.map(User::id).orElseThrow(() -> new IllegalStateException("The user no longer exists"));
	}

	/** Group names also where Keycloak puts its roles, for software that was written for it. */
	private Map<String, Object> programProfile(String username, boolean admin, Optional<User> user) {
		Map<String, Object> claims = profile(username, admin, user);
		claims.put("realm_access", Map.of("roles", claims.get("groups")));
		if (claims.containsKey("email")) {
			claims.put("email_verified", true);
		}
		return claims;
	}

	private Map<String, Object> profile(String username, boolean admin, Optional<User> user) {
		Map<String, Object> claims = new LinkedHashMap<>();
		String name = username;
		if (user.isPresent()) {
			user.get().attributes().forEach((attribute, value) -> {
				if (!RESERVED_CLAIMS.contains(attribute.toLowerCase(Locale.ROOT))) {
					claims.put(attribute, value);
				}
			});
			putIfPresent(claims, "email", user.get().email());
			putIfPresent(claims, "given_name", user.get().firstName());
			putIfPresent(claims, "family_name", user.get().lastName());
			String fullName = Stream.of(user.get().firstName(), user.get().lastName())
					.filter(Objects::nonNull).collect(Collectors.joining(" "));
			name = fullName.isEmpty() ? name : fullName;
		}
		claims.put("name", name);
		claims.put("preferred_username", username);
		claims.put("groups", admin ? List.of(UserGroup.ADMINISTRATORS) : groups(user).stream().map(UserGroup::name).toList());
		return claims;
	}

	private List<UserGroup> groups(Optional<User> user) {
		Set<String> ids = user.map(User::groups).orElse(Set.of());
		return userGroupStore.list().stream().filter(group -> ids.contains(group.id())).toList();
	}

	private static void putIfPresent(Map<String, Object> claims, String claim, String value) {
		if (value != null) {
			claims.put(claim, value);
		}
	}

	private JWTClaimsSet.Builder builder(Map<String, Object> claims, long ttlSeconds) {
		Instant now = Instant.now();
		JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder();
		claims.forEach(builder::claim);
		return builder.issuer(ssoProperties.issuerUrl())
				.issueTime(Date.from(now))
				.expirationTime(Date.from(now.plusSeconds(ttlSeconds)));
	}

	private String sign(JWTClaimsSet.Builder claims) {
		try {
			RSAKey rsaKey = signingKeyProvider.getRsaKey();
			JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).keyID(rsaKey.getKeyID()).build();
			SignedJWT jwt = new SignedJWT(header, claims.build());
			jwt.sign(new RSASSASigner(rsaKey));
			return jwt.serialize();
		} catch (JOSEException e) {
			throw new IllegalStateException("Failed to sign a token", e);
		}
	}
}
