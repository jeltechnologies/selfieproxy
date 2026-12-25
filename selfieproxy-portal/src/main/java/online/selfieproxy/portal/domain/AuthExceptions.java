package online.selfieproxy.portal.domain;

import java.util.List;

/**
 * The address patterns of the exceptions under a Server's Authentication methods, each with an
 * authentication method of its own (see {@link AuthException}). Tidying and validation live here
 * rather than in ServerController for the same reason {@link DnsLabelValidator}/{@link
 * RedirectUrlValidator} do: a rule about what an admin may type is worth testing on its own, not only
 * through a full MVC round trip.
 *
 * <p>The patterns themselves are matched by the reverse proxy, not here -- see tunnelForPath in its
 * auth_exceptions.go, which also decides which of several matching ones applies. This side only
 * rejects what could never mean what the admin intended.
 */
public final class AuthExceptions {

	/** Capped only to keep one Server from bloating every tunnel poll the agents make. */
	public static final int MAX_ENTRIES = 20;
	public static final int MAX_LENGTH = 200;

	private AuthExceptions() {
	}

	/**
	 * Tidies a submitted pattern, null if there is none (the always-present trailing blank row, or a
	 * row the admin cleared instead of removing). A run of stars is folded into one: "**" is no longer
	 * a pattern of its own, as a trailing "/*" already covers a whole folder.
	 */
	public static String normalize(String path) {
		if (path == null || path.isBlank()) {
			return null;
		}
		return path.trim().replaceAll("\\*{2,}", "*");
	}

	/**
	 * Everything wrong with the patterns of a Server, as messages ready to show on the edit page. One
	 * that covers every address is refused because it would replace the Server's own method, hiding
	 * the real one from anyone reading the page later.
	 */
	public static List<String> validate(List<String> paths) {
		List<String> errors = new java.util.ArrayList<>();
		if (paths.size() > MAX_ENTRIES) {
			errors.add("Up to " + MAX_ENTRIES + " authentication exceptions can be added.");
		}
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (String pattern : paths) {
			if (!seen.add(pattern)) {
				errors.add("Authentication exception \"" + pattern + "\" can only be added once.");
			} else if (!pattern.startsWith("/")) {
				errors.add("Authentication exception \"" + pattern + "\" must start with a slash.");
			} else if (pattern.length() > MAX_LENGTH) {
				errors.add("An authentication exception cannot be longer than " + MAX_LENGTH + " characters.");
			} else if (matchesEverything(pattern)) {
				errors.add("Authentication exception \"" + pattern
						+ "\" covers the whole server. Select the authentication method of the server instead.");
			} else if (containsIllegalCharacter(pattern)) {
				errors.add("Authentication exception \"" + pattern + "\" cannot contain spaces or control characters.");
			}
		}
		return errors;
	}

	/** "/" and "/*" each match every path the Server can serve, gate included. */
	private static boolean matchesEverything(String pattern) {
		return pattern.equals("/") || pattern.equals("/*");
	}

	/**
	 * A space would silently never match (the reverse proxy compares against an already-decoded
	 * request path, in which a real space arrives as %20 only in the raw URL), and a control
	 * character has no business in a path at all.
	 */
	private static boolean containsIllegalCharacter(String pattern) {
		for (int i = 0; i < pattern.length(); i++) {
			char c = pattern.charAt(i);
			if (c <= ' ' || c == 127) {
				return true;
			}
		}
		return false;
	}
}
