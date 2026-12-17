package online.selfieproxy.portal.boringproxy;

import java.util.Map;
import java.util.function.Function;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import online.selfieproxy.portal.boringproxy.dto.AgentStatusDto;
import online.selfieproxy.portal.boringproxy.dto.ConfigurationCopyStatusDto;
import online.selfieproxy.portal.boringproxy.dto.ApiErrorDto;
import online.selfieproxy.portal.boringproxy.dto.CreateAgentRequestDto;
import online.selfieproxy.portal.boringproxy.dto.CreateTokenRequestDto;
import online.selfieproxy.portal.boringproxy.dto.CreateTokenResponseDto;
import online.selfieproxy.portal.boringproxy.dto.CreateTunnelRequestDto;
import online.selfieproxy.portal.boringproxy.dto.RenameTokenAgentRequestDto;
import online.selfieproxy.portal.boringproxy.dto.RenameTunnelAgentRequestDto;
import online.selfieproxy.portal.boringproxy.dto.TokenDataDto;
import online.selfieproxy.portal.boringproxy.dto.TunnelDto;
import online.selfieproxy.portal.config.BoringProxyProperties;

import tools.jackson.databind.ObjectMapper;

/**
 * Thin wrapper around BoringProxy's own REST API, mounted at /rest on the
 * admin domain -- internal only, never advertised or documented for outside
 * consumers. Every call is authenticated with the ephemeral internal REST
 * token (see InternalTokenProvider) -- a machine-to-machine credential
 * unrelated to whoever is logged into the Selfie Proxy portal.
 */
@Component
public class BoringProxyClient {

	/** boringproxy's own error text for a tunnel that no longer exists -- "for domain" is appended on the GET path only (see api.go). */
	private static final String TUNNEL_MISSING_MESSAGE = "Tunnel doesn't exist";

	private final RestClient restClient;
	private final InternalTokenProvider tokenProvider;
	private final ObjectMapper objectMapper = new ObjectMapper();

	public BoringProxyClient(BoringProxyProperties properties, InternalTokenProvider tokenProvider) {
		this.tokenProvider = tokenProvider;
		this.restClient = RestClient.builder()
				.baseUrl(properties.restBaseUrl())
				.defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {
					ApiErrorDto error = readError(res);
					throw new BoringProxyException(res.getStatusCode().value(),
							error != null ? error.error() : "BoringProxy request failed");
				})
				.build();
	}

	private ApiErrorDto readError(ClientHttpResponse res) {
		try {
			return objectMapper.readValue(res.getBody(), ApiErrorDto.class);
		} catch (Exception e) {
			return null;
		}
	}

	/** Runs a REST call with the current internal token; on a 401/403 (token rotated by a boringproxy restart), re-reads the token and retries once. */
	private <T> T withToken(Function<String, T> call) {
		try {
			return call.apply(tokenProvider.get());
		} catch (BoringProxyException e) {
			if (e.statusCode() != 401 && e.statusCode() != 403) {
				throw e;
			}
			tokenProvider.invalidate();
			return call.apply(tokenProvider.get());
		}
	}

	public Map<String, AgentStatusDto> listAgents() {
		return withToken(token -> restClient.get()
				.uri("/agents")
				.header("access_token", token)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, AgentStatusDto>>() {
				}));
	}

	public void createAgent(String owner, String agentName) {
		withToken((Function<String, Void>) token -> {
			restClient.post()
					.uri("/agents")
					.header("access_token", token)
					.body(new CreateAgentRequestDto(owner, agentName))
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	public void deleteAgent(String owner, String agentName) {
		withToken((Function<String, Void>) token -> {
			restClient.delete()
					.uri("/agents/{owner}/{agentName}", owner, agentName)
					.header("access_token", token)
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	public Map<String, TokenDataDto> listTokens() {
		return withToken(token -> restClient.get()
				.uri("/tokens")
				.header("access_token", token)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, TokenDataDto>>() {
				}));
	}

	/** Mints a new secret (an agent-scoped access token) for the given agent. */
	public String createToken(String owner, String agent) {
		CreateTokenResponseDto response = withToken(token -> restClient.post()
				.uri("/tokens")
				.header("access_token", token)
				.body(new CreateTokenRequestDto(owner, agent))
				.retrieve()
				.body(CreateTokenResponseDto.class));
		return response.token();
	}

	/** Re-points an existing secret at a different agent name, keeping the secret string itself unchanged. */
	public void renameTokenAgent(String secret, String newAgentName) {
		withToken((Function<String, Void>) token -> {
			restClient.patch()
					.uri("/tokens/{secret}", secret)
					.header("access_token", token)
					.body(new RenameTokenAgentRequestDto(newAgentName))
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	public void deleteToken(String secret) {
		withToken((Function<String, Void>) token -> {
			restClient.delete()
					.uri("/tokens/{secret}", secret)
					.header("access_token", token)
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	public Map<String, TunnelDto> listTunnels() {
		return withToken(token -> restClient.get()
				.uri("/tunnels")
				.header("access_token", token)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, TunnelDto>>() {
				}));
	}

	/** Domain -> CA error message for every managed certificate whose latest renewal failed (see selfieproxy-reverseproxy's cert_events.go). */
	public Map<String, String> listCertRenewalFailures() {
		return withToken(token -> restClient.get()
				.uri("/cert-renewal-failures")
				.header("access_token", token)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, String>>() {
				}));
	}

	/** Per homelab: what its agent last reported about its automatic configuration copies -- see ConfigurationCopyStatusDto. */
	public Map<String, ConfigurationCopyStatusDto> listConfigurationCopies() {
		return withToken(token -> restClient.get()
				.uri("/configuration-copies")
				.header("access_token", token)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, ConfigurationCopyStatusDto>>() {
				}));
	}

	/** Every certificate file in boringproxy's certmagic storage: storage key -> base64 bytes. Private keys included, so only ever put in an agent-key-encrypted copy. */
	public Map<String, String> exportCertificates() {
		return withToken(token -> restClient.get()
				.uri("/certificates")
				.header("access_token", token)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, String>>() {
				}));
	}

	/** Stores the certificate files boringproxy doesn't have yet (existing ones are kept); returns how many it stored. */
	public int importCertificates(Map<String, String> files) {
		Map<String, Integer> result = withToken(token -> restClient.post()
				.uri("/certificates")
				.header("access_token", token)
				.body(files)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, Integer>>() {
				}));
		return result == null ? 0 : result.getOrDefault("imported", 0);
	}

	public TunnelDto createTunnel(CreateTunnelRequestDto request) {
		return withToken(token -> restClient.post()
				.uri("/tunnels")
				.header("access_token", token)
				.body(request)
				.retrieve()
				.body(TunnelDto.class));
	}

	/** Like createTunnel, but boringproxy answers at once and obtains the certificate in the background (self-signed until then) -- for a restore, which creates many tunnels. */
	public TunnelDto createTunnelCertInBackground(CreateTunnelRequestDto request) {
		return withToken(token -> restClient.post()
				.uri("/tunnels?cert=background")
				.header("access_token", token)
				.body(request)
				.retrieve()
				.body(TunnelDto.class));
	}

	/** Re-points an existing tunnel at a different agent name, without touching its connection details. */
	public void renameTunnelAgent(String domain, String newAgentName) {
		withToken((Function<String, Void>) token -> {
			restClient.patch()
					.uri("/tunnels/{domain}", domain)
					.header("access_token", token)
					.body(new RenameTunnelAgentRequestDto(newAgentName))
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	public TunnelDto getTunnel(String domain) {
		return withToken(token -> restClient.get()
				.uri("/tunnels/{domain}", domain)
				.header("access_token", token)
				.retrieve()
				.body(TunnelDto.class));
	}

	/** Null rather than an exception when boringproxy has no tunnel for the domain -- a Server can outlive its tunnel (see TunnelRepairService). */
	public TunnelDto getTunnelOrNull(String domain) {
		try {
			return getTunnel(domain);
		} catch (BoringProxyException e) {
			if (e.statusCode() != 404) {
				throw e;
			}
			return null;
		}
	}

	/** Deleting a tunnel that is already gone must never block the caller's own cleanup -- boringproxy answers that with a 400, not a 404. */
	public void deleteTunnelIfPresent(String domain) {
		try {
			deleteTunnel(domain);
		} catch (BoringProxyException e) {
			if (!e.getMessage().startsWith(TUNNEL_MISSING_MESSAGE)) {
				throw e;
			}
		}
	}

	/** Ends every single sign on session of one user on every server at once, instead of at its next regular check. */
	public void endSsoSessions(String subject) {
		withToken((Function<String, Void>) token -> {
			restClient.delete()
					.uri("/sso-sessions?subject={subject}", subject)
					.header("access_token", token)
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	public void deleteTunnel(String domain) {
		withToken((Function<String, Void>) token -> {
			restClient.delete()
					.uri("/tunnels/{domain}", domain)
					.header("access_token", token)
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}
}
