package online.selfieproxy.identityprovider.internalapi.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * An OIDC client, see Program. secret: only sent by the portal, to set a new one; null keeps the current one. encryptedSecret comes along with
 * it. secretHash: only sent to the portal, and back again by a configuration import.
 */
public record ProgramDto(String id, String clientId, String type, boolean serviceLogin,
		@JsonInclude(JsonInclude.Include.NON_NULL) String secret, String secretHash, String encryptedSecret,
		List<String> redirectUris, List<String> postLogoutUris, List<String> groups, String loginPageId, String loginPageName) {
}
