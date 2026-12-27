package online.selfieproxy.identityprovider.domain;

import java.util.List;

/**
 * An OIDC client: another program that lets its users log in here. boringproxy isn't one of these: it is built in and
 * has the client ID BORINGPROXY_CLIENT_ID.
 *
 * id: random and never changes. Everything refers to it, so that clientId can be changed too.
 * serviceLogin: a WEBSITE that may also log in as itself, without a user. A SERVICE always may.
 * secretHash: bcrypt, what the secret is checked against. encryptedSecret: the same secret, only for showing it in the portal, which
 * has the key; null if it can't be shown, eg. after importing a configuration without that key.
 * redirectUris, postLogoutUris: see RedirectAddress.
 * groups: ids of the user groups that may log in, none meaning only the admin.
 * loginPageId, loginPageName: see LoginPages. Null for the Default login page and for the client ID as the name on it.
 */
public record Program(String id, String clientId, ProgramType type, boolean serviceLogin, String secretHash,
		String encryptedSecret, List<String> redirectUris, List<String> postLogoutUris, List<String> groups,
		String loginPageId, String loginPageName) {

	public static final String BORINGPROXY_CLIENT_ID = "selfieproxy";

	public Program {
		redirectUris = redirectUris == null ? List.of() : List.copyOf(redirectUris);
		postLogoutUris = postLogoutUris == null ? List.of() : List.copyOf(postLogoutUris);
		groups = groups == null ? List.of() : List.copyOf(groups);
	}

	public boolean mayLogInAsItself() {
		return type == ProgramType.SERVICE || (type == ProgramType.WEBSITE && serviceLogin);
	}

	public boolean allowsRedirectTo(String address) {
		return matches(redirectUris, address);
	}

	public boolean allowsRedirectAfterLogoutTo(String address) {
		return matches(postLogoutUris, address);
	}

	/** Only a program in the browser asks for its tokens from there. */
	public boolean allowsOrigin(String origin) {
		return type == ProgramType.BROWSER && redirectUris.stream().anyMatch(uri -> RedirectAddress.parse(uri).matchesOrigin(origin));
	}

	private static boolean matches(List<String> allowed, String address) {
		return allowed.stream().anyMatch(uri -> RedirectAddress.parse(uri).matches(address));
	}

	Program withoutGroup(String groupId) {
		return new Program(id, clientId, type, serviceLogin, secretHash, encryptedSecret, redirectUris, postLogoutUris,
				groups.stream().filter(group -> !group.equals(groupId)).toList(), loginPageId, loginPageName);
	}
}
