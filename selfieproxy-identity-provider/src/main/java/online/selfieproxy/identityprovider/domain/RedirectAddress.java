package online.selfieproxy.identityprovider.domain;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An address that an OIDC client may be sent to after logging in or out: exact, or with a wildcard as the whole first
 * part of the domain (every subdomain, at any depth) or at the end of the path (everything below it).
 *
 * A code is sent to whatever matches, so a requested address is taken apart and compared piece by piece, never as text,
 * and refused if there is anything in it that a browser could read differently.
 */
public final class RedirectAddress {

	private static final String LABELS = "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*";
	private static final Pattern ENTERED = Pattern.compile("(https?)://(\\*\\.)?(" + LABELS + ")(?::(\\d{1,5}))?(/[^*#]*)?(\\*)?");
	private static final Pattern REQUESTED = Pattern.compile("(https?)://(" + LABELS + ")(?::(\\d{1,5}))?(/[^?#]*)?(\\?[^#]*)?");
	/** What may be in an address at all: printable ASCII without what is never valid in one. */
	private static final Pattern PLAIN = Pattern.compile("[!-~&&[^\\\\\"<>^`{|}]]+");
	/** Parts of a path that can lead out of it, encoded or not. */
	private static final Pattern ESCAPING = Pattern.compile("(?i).*(/\\.{1,2}(/|$)|%2e|%2f|%5c|%00).*");

	private final String scheme;
	private final boolean everySubdomain;
	private final String host;
	private final int port;
	private final String path;
	private final boolean everythingBelow;

	private RedirectAddress(String scheme, boolean everySubdomain, String host, int port, String path, boolean everythingBelow) {
		this.scheme = scheme;
		this.everySubdomain = everySubdomain;
		this.host = host;
		this.port = port;
		this.path = path;
		this.everythingBelow = everythingBelow;
	}

	/**
	 * Without https:// in front it means every path on that domain, as does a wildcard domain without a path.
	 * @throws IllegalArgumentException with a message for the admin.
	 */
	public static RedirectAddress parse(String entered) {
		String text = entered.trim();
		boolean schemeless = !text.contains("://");
		Matcher matcher = ENTERED.matcher(lowerHost(schemeless ? "https://" + text : text));
		if (!PLAIN.matcher(text).matches() || !matcher.matches()) {
			throw invalid(text);
		}
		String scheme = matcher.group(1);
		boolean everySubdomain = matcher.group(2) != null;
		String host = matcher.group(3);
		boolean local = host.equals("localhost") || host.equals("127.0.0.1");
		if (scheme.equals("http") && !local) {
			throw new IllegalArgumentException(text + " must start with https://.");
		}
		if (everySubdomain && (!host.contains(".") || host.matches("[0-9.]+"))) {
			throw invalid(text);
		}
		String path = matcher.group(5);
		boolean everythingBelow = matcher.group(6) != null;
		if (path == null) {
			if (everythingBelow) {
				throw invalid(text);
			}
			path = "/";
			everythingBelow = schemeless || everySubdomain;
		}
		if (ESCAPING.matcher(path).matches() || (everythingBelow && (!path.endsWith("/") || path.contains("?")))) {
			throw invalid(text);
		}
		return new RedirectAddress(scheme, everySubdomain, host, port(scheme, matcher.group(4), text), path, everythingBelow);
	}

	public boolean matches(String requested) {
		if (requested == null || !PLAIN.matcher(requested).matches()) {
			return false;
		}
		Matcher matcher = REQUESTED.matcher(lowerHost(requested));
		if (!matcher.matches() || !matchesOrigin(matcher.group(1), matcher.group(2), matcher.group(3))) {
			return false;
		}
		String requestedPath = matcher.group(4) == null ? "/" : matcher.group(4);
		if (ESCAPING.matcher(requestedPath).matches()) {
			return false;
		}
		if (everythingBelow) {
			return requestedPath.startsWith(path);
		}
		return (requestedPath + (matcher.group(5) == null ? "" : matcher.group(5))).equals(path);
	}

	/** Whether pages on this origin (the browser's Origin header) can be the ones this address belongs to. */
	public boolean matchesOrigin(String origin) {
		Matcher matcher = origin == null ? null : REQUESTED.matcher(origin);
		return matcher != null && matcher.matches() && matcher.group(4) == null && matcher.group(5) == null
				&& matchesOrigin(matcher.group(1), matcher.group(2), matcher.group(3));
	}

	private boolean matchesOrigin(String otherScheme, String otherHost, String otherPort) {
		int number = otherPort == null ? defaultPort(otherScheme) : Integer.parseInt(otherPort);
		return scheme.equals(otherScheme) && port == number
				&& (everySubdomain ? otherHost.endsWith("." + host) : otherHost.equals(host));
	}

	/** Scheme and domain ignore case, the rest doesn't. */
	private static String lowerHost(String address) {
		int start = address.indexOf("://");
		if (start < 0) {
			return address;
		}
		int end = start + 3;
		while (end < address.length() && "/?#".indexOf(address.charAt(end)) < 0) {
			end++;
		}
		return address.substring(0, end).toLowerCase(Locale.ROOT) + address.substring(end);
	}

	private static int port(String scheme, String port, String entered) {
		if (port == null) {
			return defaultPort(scheme);
		}
		int number = Integer.parseInt(port);
		if (number < 1 || number > 65535) {
			throw invalid(entered);
		}
		return number;
	}

	private static int defaultPort(String scheme) {
		return scheme.equals("https") ? 443 : 80;
	}

	private static IllegalArgumentException invalid(String entered) {
		return new IllegalArgumentException(entered + " is not a valid address.");
	}

	/** Complete, as it is stored and shown. */
	@Override
	public String toString() {
		return scheme + "://" + (everySubdomain ? "*." : "") + host + (port == defaultPort(scheme) ? "" : ":" + port)
				+ path + (everythingBelow ? "*" : "");
	}
}
