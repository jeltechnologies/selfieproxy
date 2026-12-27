package online.selfieproxy.portal.identityprovider.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Mirrors selfieproxy-identity-provider's own ProgramDto: an OIDC client, which lets its users log in there. type is WEBSITE,
 * BROWSER or SERVICE. secret: only sent, to set a new one; null keeps the current one. encryptedSecret: the same one, encrypted here with
 * NetworkServiceCredentialCipher so that it can be shown; null if it can't be. secretHash: only for a configuration export.
 */
public record ProgramDto(String id, String clientId, String type, boolean serviceLogin,
		@JsonInclude(JsonInclude.Include.NON_NULL) String secret, String secretHash, String encryptedSecret,
		List<String> redirectUris, List<String> postLogoutUris, List<String> groups, String loginPageId, String loginPageName) {
}
