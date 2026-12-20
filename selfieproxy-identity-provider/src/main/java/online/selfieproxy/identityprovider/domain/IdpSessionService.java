package online.selfieproxy.identityprovider.domain;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import online.selfieproxy.identityprovider.config.SsoProperties;

/**
 * This IdP's own login session -- what actually makes sign-on "single":
 * without it, every single-sign-on-protected domain's authorization round trip would
 * always re-show the login form here, even moments after authenticating for
 * a different domain -- and the refresh tokens boringproxy uses to ask, every few minutes,
 * whether the login behind one of its own sessions still stands.
 *
 * The two end differently. The browser's session has the server-wide limits (or the longer
 * "Remember me" one, never for the admin, who can reach the portal and every homelab). A refresh
 * token has no limit of its own beyond UNUSED_REFRESH_TOKEN_TTL, since boringproxy applies the
 * limits itself; it ends when the user logs out. Both end as soon as the user is removed, renamed
 * or disabled or the password changes: each login remembers the password hash it was opened with,
 * and every use compares that with the stored record. Checking here, rather than ending logins from
 * every place that edits a user, means no such place can be forgotten -- endLoginsOf only makes it
 * show at once on the Users page.
 *
 * Refresh tokens are not replaced on use: they only ever travel between boringproxy and this
 * server, and never reach a browser.
 *
 * Persisted, so that a restart doesn't log everyone out. Only hashes of the tokens are stored.
 */
@Component
public class IdpSessionService {

	private static final Logger log = LoggerFactory.getLogger(IdpSessionService.class);

	private static final String COOKIE_NAME = "selfieproxy_idp_session";
	private static final SecureRandom RANDOM = new SecureRandom();
	/** A refresh token boringproxy hasn't used for this long belongs to a session that is long over. */
	private static final Duration UNUSED_REFRESH_TOKEN_TTL = Duration.ofDays(31);
	/** Activity is written to disk at most this often, which is as much of it as a restart can lose. */
	private static final Duration ACTIVITY_SAVE_INTERVAL = Duration.ofMinutes(1);

	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.build();
	private final SsoProperties properties;
	private final AdminUserStore adminUserStore;
	private final UserStore userStore;
	private final Path path;
	private final Map<String, Entry> sessions = new HashMap<>();
	private final Map<String, Entry> refreshTokens = new HashMap<>();

	public IdpSessionService(SsoProperties properties, AdminUserStore adminUserStore, UserStore userStore) {
		this.properties = properties;
		this.adminUserStore = adminUserStore;
		this.userStore = userStore;
		this.path = Path.of(properties.sessionStorePath());
		load();
	}

	/**
	 * Mints a new session and sets its cookie on the response -- call this once, right after a
	 * successful login/password-change, with the hash that password was checked against. The same
	 * user logging in again in the same browser (a client's max_age asked for it)
	 * continues the same login, so that logging out still reaches every server.
	 */
	public synchronized Login startSession(HttpServletRequest request, HttpServletResponse response, String username,
			boolean isAdmin, String passwordHash, boolean rememberMe) {
		Instant now = Instant.now();
		sweep(now);

		String loginId = randomToken();
		String previousToken = readCookie(request);
		Entry previous = previousToken == null ? null : sessions.remove(hash(previousToken));
		if (previous != null) {
			if (previous.login().username().equals(username) && credentialsUnchanged(previous.login())) {
				loginId = previous.login().id();
			} else {
				endLogin(previous.login().id());
			}
		}

		String token = randomToken();
		Login login = new Login(loginId, username, isAdmin, hash(passwordHash), now,
				rememberMe && !isAdmin && properties.rememberMeDays() > 0);
		sessions.put(hash(token), new Entry(login, now));
		save();
		if (isAdmin) {
			adminUserStore.recordLogin(now);
		} else {
			userStore.recordLogin(username, now);
		}

		response.addHeader("Set-Cookie", COOKIE_NAME + "=" + token
				+ "; Path=/; Max-Age=" + maxAge(login).toSeconds() + "; HttpOnly; Secure; SameSite=Lax");
		return login;
	}

	/**
	 * Present if the browser presents a still-valid session cookie -- slides the idle deadline
	 * on success. maxAgeSeconds is OIDC's max_age, null when the
	 * request has none: a session whose password was entered longer ago than that is not used, but
	 * is left in place, since it is still good enough for every request without a max_age.
	 */
	public synchronized Optional<Login> validate(HttpServletRequest request, Long maxAgeSeconds) {
		String token = readCookie(request);
		Entry session = token == null ? null : sessions.get(hash(token));
		if (session == null) {
			return Optional.empty();
		}
		Login login = session.login();
		if (!credentialsUnchanged(login)) {
			endLogin(login.id());
			save();
			return Optional.empty();
		}
		Instant now = Instant.now();
		if (isExpired(session, now)) {
			return Optional.empty();
		}
		if (maxAgeSeconds != null && now.getEpochSecond() - login.authenticatedAt().getEpochSecond() >= maxAgeSeconds) {
			return Optional.empty();
		}
		sessions.put(hash(token), new Entry(login, now));
		if (session.lastUsed().plus(ACTIVITY_SAVE_INTERVAL).isBefore(now)) {
			save();
		}
		return Optional.of(login);
	}

	public synchronized String issueRefreshToken(Login login) {
		String token = randomToken();
		refreshTokens.put(hash(token), new Entry(login, Instant.now()));
		save();
		return token;
	}

	/** Present while the login the token was issued for still stands. Counts as activity for the browser's own session too, unless that has already expired. */
	public synchronized Optional<Login> refresh(String refreshToken) {
		Entry entry = refreshTokens.get(hash(refreshToken));
		Instant now = Instant.now();
		if (entry == null || isUnused(entry, now)) {
			return Optional.empty();
		}
		Login login = entry.login();
		if (!credentialsUnchanged(login)) {
			endLogin(login.id());
			save();
			return Optional.empty();
		}
		refreshTokens.put(hash(refreshToken), new Entry(login, now));
		sessions.replaceAll((token, session) -> session.login().id().equals(login.id()) && !isExpired(session, now)
				? new Entry(session.login(), now) : session);
		save();
		return Optional.of(login);
	}

	/** Ends the login server-side (if any), refresh tokens included, and clears the cookie -- call on explicit logout. */
	public synchronized void invalidate(HttpServletRequest request, HttpServletResponse response) {
		String token = readCookie(request);
		Entry session = token == null ? null : sessions.get(hash(token));
		if (session != null) {
			endLogin(session.login().id());
			save();
		}
		response.addHeader("Set-Cookie", COOKIE_NAME + "=; Path=/; Max-Age=0; HttpOnly; Secure; SameSite=Lax");
	}

	/** Ends every login of this non-admin user at once, in every browser -- on disabling, removing or a password change. */
	public synchronized void endLoginsOf(String username) {
		sessions.values().removeIf(session -> !session.login().admin() && session.login().username().equals(username));
		refreshTokens.values().removeIf(entry -> !entry.login().admin() && entry.login().username().equals(username));
		save();
	}

	/**
	 * Per username, the login that lasts longest: when the password has to be typed again, unless there's
	 * activity first. Activity on a server reaches this only through boringproxy's regular check, so it is
	 * up to ssoRecheckInterval (5 minutes) behind.
	 */
	public synchronized Map<String, ActiveLogin> activeLogins() {
		Instant now = Instant.now();
		Map<String, ActiveLogin> result = new HashMap<>();
		for (Entry session : sessions.values()) {
			Login login = session.login();
			if (isExpired(session, now) || !credentialsUnchanged(login)) {
				continue;
			}
			ActiveLogin active = new ActiveLogin(endsAt(session), isRemembered(login));
			result.merge(login.username(), active, (a, b) -> a.endsAt().isAfter(b.endsAt()) ? a : b);
		}
		return result;
	}

	public record ActiveLogin(Instant endsAt, boolean rememberMe) {
	}

	private Instant endsAt(Entry session) {
		Login login = session.login();
		Instant max = login.authenticatedAt().plus(maxAge(login));
		if (isRemembered(login)) {
			return max;
		}
		Instant idle = session.lastUsed().plus(Duration.ofMinutes(properties.sessionIdleMinutes()));
		return idle.isBefore(max) ? idle : max;
	}

	private void endLogin(String loginId) {
		sessions.values().removeIf(session -> session.login().id().equals(loginId));
		refreshTokens.values().removeIf(entry -> entry.login().id().equals(loginId));
	}

	private boolean credentialsUnchanged(Login login) {
		if (login.admin()) {
			AdminUser admin = adminUserStore.load();
			return admin.username().equals(login.username()) && hash(admin.passwordHash()).equals(login.passwordFingerprint());
		}
		return userStore.find(login.username())
				.filter(user -> !user.disabled() && user.passwordHash() != null && hash(user.passwordHash()).equals(login.passwordFingerprint()))
				.isPresent();
	}

	private boolean isRemembered(Login login) {
		return login.rememberMe() && properties.rememberMeDays() * 24 * 60 > properties.sessionMaxMinutes();
	}

	private Duration maxAge(Login login) {
		return isRemembered(login) ? Duration.ofDays(properties.rememberMeDays()) : Duration.ofMinutes(properties.sessionMaxMinutes());
	}

	private boolean isExpired(Entry session, Instant now) {
		Login login = session.login();
		if (now.isAfter(login.authenticatedAt().plus(maxAge(login)))) {
			return true;
		}
		return !isRemembered(login) && now.isAfter(session.lastUsed().plus(Duration.ofMinutes(properties.sessionIdleMinutes())));
	}

	private static boolean isUnused(Entry refreshToken, Instant now) {
		return now.isAfter(refreshToken.lastUsed().plus(UNUSED_REFRESH_TOKEN_TTL));
	}

	/** An expired session is kept while its login still has refresh tokens, since it is what a later logout finds them by. */
	private void sweep(Instant now) {
		refreshTokens.values().removeIf(entry -> isUnused(entry, now));
		Set<String> loginsInUse = refreshTokens.values().stream().map(entry -> entry.login().id()).collect(Collectors.toSet());
		sessions.values().removeIf(session -> isExpired(session, now) && !loginsInUse.contains(session.login().id()));
	}

	private void load() {
		if (!Files.exists(path)) {
			return;
		}
		try {
			State state = objectMapper.readValue(path.toFile(), State.class);
			sessions.putAll(state.sessions());
			refreshTokens.putAll(state.refreshTokens());
		} catch (Exception e) {
			sessions.clear();
			log.warn("Failed to read {}, everyone has to log in again", path, e);
		}
	}

	/** A failure is not fatal: logins keep working from memory, they just don't survive a restart. */
	private void save() {
		try {
			Path directory = path.toAbsolutePath().getParent();
			Files.createDirectories(directory);
			Path temporary = Files.createTempFile(directory, "login-sessions", ".tmp");
			try {
				objectMapper.writeValue(temporary.toFile(), new State(sessions, refreshTokens));
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} finally {
				Files.deleteIfExists(temporary);
			}
		} catch (IOException | RuntimeException e) {
			log.warn("Failed to write {}", path, e);
		}
	}

	private static String readCookie(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies == null) {
			return null;
		}
		for (Cookie cookie : cookies) {
			if (COOKIE_NAME.equals(cookie.getName())) {
				return cookie.getValue();
			}
		}
		return null;
	}

	private static String hash(String value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String randomToken() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/** A browser session or a refresh token, stored under the hash of its token. */
	private record Entry(Login login, Instant lastUsed) {
	}

	private record State(Map<String, Entry> sessions, Map<String, Entry> refreshTokens) {
	}
}
