package online.selfieproxy.portal.boringproxy.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Mirrors BoringProxy's CreateTunnelRequest REST shape. BoringProxy's REST API
 * decodes JSON bodies into the same kebab-case keys its form/query-param API uses
 * (see rest_api.go's parseJSONBody), so these property names must stay hyphenated
 * regardless of the global snake_case Jackson naming strategy.
 */
public record CreateTunnelRequestDto(
		String domain,
		String owner,
		@JsonProperty("agent-name") String agentName,
		@JsonProperty("client-port") Integer clientPort,
		@JsonProperty("client-addr") String clientAddr,
		@JsonProperty("tunnel-port") Integer tunnelPort,
		@JsonProperty("allow-external-tcp") Boolean allowExternalTcp,
		@JsonProperty("password-protect") Boolean passwordProtect,
		String username,
		String password,
		@JsonProperty("tls-termination") String tlsTermination,
		@JsonProperty("sso-protect") Boolean ssoProtect,
		@JsonProperty("token-protect") Boolean tokenProtect,
		@JsonProperty("token-header") String tokenHeader,
		@JsonProperty("token-value") String tokenValue,
		@JsonProperty("auth-exceptions") String authExceptions,
		@JsonProperty("ssh-server-addr") String sshServerAddr,
		@JsonProperty("ssh-server-port") Integer sshServerPort,
		@JsonProperty("sso-groups") String ssoGroups,
		@JsonProperty("oidc-client") String oidcClient) {

	public CreateTunnelRequestDto(String domain, String owner, String agentName, Integer clientPort, String clientAddr,
			Integer tunnelPort, Boolean allowExternalTcp, Boolean passwordProtect, String username, String password,
			String tlsTermination, Boolean ssoProtect, Boolean tokenProtect, String tokenHeader, String tokenValue,
			String authExceptions, String sshServerAddr, Integer sshServerPort) {
		this(domain, owner, agentName, clientPort, clientAddr, tunnelPort, allowExternalTcp, passwordProtect, username,
				password, tlsTermination, ssoProtect, tokenProtect, tokenHeader, tokenValue, authExceptions, sshServerAddr,
				sshServerPort, null, null);
	}
}
