package online.selfieproxy.identityprovider.web;

/**
 * Where Keycloak has its endpoints below the issuer. Software written for Keycloak often has these fixed instead of
 * reading them from the discovery document, so every endpoint is reachable here too.
 */
final class KeycloakPaths {

	private static final String BASE = "/protocol/openid-connect";

	static final String AUTHORIZE = BASE + "/auth";
	static final String TOKEN = BASE + "/token";
	static final String CERTS = BASE + "/certs";
	static final String USERINFO = BASE + "/userinfo";
	static final String LOGOUT = BASE + "/logout";

	private KeycloakPaths() {
	}
}
