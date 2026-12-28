package online.selfieproxy.identityprovider.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.config.SsoProperties;
import online.selfieproxy.identityprovider.domain.SigningKeyProvider;

/** OIDC discovery document and JWKS -- the only "client registration" this IdP does is the single hardcoded public client, so there is no dynamic registration endpoint here. */
@RestController
public class DiscoveryController {

	private final SsoProperties properties;
	private final SigningKeyProvider signingKeyProvider;

	public DiscoveryController(SsoProperties properties, SigningKeyProvider signingKeyProvider) {
		this.properties = properties;
		this.signingKeyProvider = signingKeyProvider;
	}

	@GetMapping("/.well-known/openid-configuration")
	public Map<String, Object> discovery() {
		String issuer = properties.issuerUrl();
		Map<String, Object> doc = new LinkedHashMap<>();
		doc.put("issuer", issuer);
		doc.put("authorization_endpoint", issuer + "/authorize");
		doc.put("token_endpoint", issuer + "/token");
		doc.put("jwks_uri", issuer + "/jwks.json");
		doc.put("userinfo_endpoint", issuer + "/userinfo");
		doc.put("end_session_endpoint", issuer + "/logout");
		doc.put("response_types_supported", List.of("code"));
		doc.put("response_modes_supported", List.of("query"));
		doc.put("request_parameter_supported", false);
		doc.put("request_uri_parameter_supported", false);
		doc.put("grant_types_supported", List.of("authorization_code", "refresh_token", "client_credentials"));
		doc.put("subject_types_supported", List.of("public"));
		doc.put("id_token_signing_alg_values_supported", List.of("RS256"));
		doc.put("scopes_supported", TokenController.SCOPES);
		doc.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post", "none"));
		doc.put("code_challenge_methods_supported", List.of("S256"));
		doc.put("claims_supported", List.of("iss", "sub", "aud", "iat", "exp", "nonce", "azp", "sid", "email", "email_verified", "name", "given_name",
				"family_name", "preferred_username", "is_admin", "groups", "group_ids", "auth_time"));
		return doc;
	}

	@GetMapping({"/jwks.json", KeycloakPaths.CERTS})
	public Map<String, Object> jwks() {
		return Map.of("keys", List.of(signingKeyProvider.getRsaKey().toPublicJWK().toJSONObject()));
	}
}
