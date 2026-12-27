package online.selfieproxy.portal.identityprovider;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import online.selfieproxy.portal.identityprovider.dto.ApiErrorDto;
import online.selfieproxy.portal.identityprovider.dto.CreateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.LoginLanguageDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramResultDto;
import online.selfieproxy.portal.identityprovider.dto.UpdateUserRequestDto;
import online.selfieproxy.portal.identityprovider.dto.UserExportDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserSummaryDto;

import tools.jackson.databind.ObjectMapper;

/**
 * Thin client for identity-provider's internal Users API -- reachable only
 * over the Docker bridge network (identity-provider.internal-base-url points
 * at its second, unpublished Tomcat connector), authenticated with the
 * ephemeral token IdentityProviderTokenProvider reads. Mirrors
 * BoringProxyClient's shape exactly (same RestClient/withToken/ApiErrorDto
 * pattern), just pointed at a different internal service.
 */
@Component
public class IdentityProviderClient {

	private static final String TOKEN_HEADER = "X-Selfieproxy-Internal-Token";

	private final RestClient restClient;
	private final IdentityProviderTokenProvider tokenProvider;
	private final ObjectMapper objectMapper = new ObjectMapper();

	public IdentityProviderClient(IdentityProviderProperties properties, IdentityProviderTokenProvider tokenProvider) {
		this.tokenProvider = tokenProvider;
		this.restClient = RestClient.builder()
				.baseUrl(properties.internalBaseUrl())
				.defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {
					ApiErrorDto error = readError(res);
					throw new IdentityProviderException(res.getStatusCode().value(),
							error != null ? error.error() : "Identity provider request failed");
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

	/** Runs a REST call with the current internal token; on a 401 (token rotated by an identity-provider restart), re-reads the token and retries once. */
	private <T> T withToken(Function<String, T> call) {
		try {
			return call.apply(tokenProvider.get());
		} catch (IdentityProviderException e) {
			if (e.statusCode() != 401) {
				throw e;
			}
			tokenProvider.invalidate();
			return call.apply(tokenProvider.get());
		}
	}

	public List<UserSummaryDto> listUsers() {
		return withToken(token -> restClient.get()
				.uri("/internal/users")
				.header(TOKEN_HEADER, token)
				.retrieve()
				.body(new ParameterizedTypeReference<List<UserSummaryDto>>() {
				}));
	}

	public Optional<UserSummaryDto> findUser(String username) {
		try {
			return Optional.ofNullable(withToken(token -> restClient.get()
					.uri("/internal/users/{username}", username)
					.header(TOKEN_HEADER, token)
					.retrieve()
					.body(UserSummaryDto.class)));
		} catch (IdentityProviderException e) {
			if (e.statusCode() == 404) {
				return Optional.empty();
			}
			throw e;
		}
	}

	public UserResultDto createUser(CreateUserRequestDto request) {
		return withToken(token -> restClient.post()
				.uri("/internal/users")
				.header(TOKEN_HEADER, token)
				.body(request)
				.retrieve()
				.body(UserResultDto.class));
	}

	public UserResultDto updateUser(String username, UpdateUserRequestDto request) {
		return withToken(token -> restClient.put()
				.uri("/internal/users/{username}", username)
				.header(TOKEN_HEADER, token)
				.body(request)
				.retrieve()
				.body(UserResultDto.class));
	}

	/** Those that are part of Selfie Proxy, by name. */
	public List<LoginLanguageDto> listLoginLanguages() {
		return withToken(token -> restClient.get()
				.uri("/internal/login-languages")
				.header(TOKEN_HEADER, token)
				.retrieve()
				.body(new ParameterizedTypeReference<List<LoginLanguageDto>>() {
				}));
	}

	/** By name, without the built-in Administrators. */
	public List<UserGroupDto> listUserGroups() {
		return withToken(token -> restClient.get()
				.uri("/internal/user-groups")
				.header(TOKEN_HEADER, token)
				.retrieve()
				.body(new ParameterizedTypeReference<List<UserGroupDto>>() {
				}));
	}

	public UserGroupResultDto addUserGroup(String name) {
		return postUserGroup("/internal/user-groups", new UserGroupDto(null, name, 0));
	}

	/** Returns the id to use on this server, which differs if a group with this name already exists. */
	public UserGroupResultDto importUserGroup(String id, String name) {
		return postUserGroup("/internal/user-groups-import", new UserGroupDto(id, name, 0));
	}

	private UserGroupResultDto postUserGroup(String uri, UserGroupDto group) {
		return withToken(token -> restClient.post()
				.uri(uri)
				.header(TOKEN_HEADER, token)
				.body(group)
				.retrieve()
				.body(UserGroupResultDto.class));
	}

	public UserGroupResultDto renameUserGroup(String id, String name) {
		return withToken(token -> restClient.put()
				.uri("/internal/user-groups/{id}", id)
				.header(TOKEN_HEADER, token)
				.body(new UserGroupDto(id, name, 0))
				.retrieve()
				.body(UserGroupResultDto.class));
	}

	/** Makes exactly these users its members. Returns the ones who were added or taken out. */
	public List<String> setUserGroupMembers(String id, List<String> usernames) {
		return withToken(token -> restClient.put()
				.uri("/internal/user-groups/{id}/members", id)
				.header(TOKEN_HEADER, token)
				.body(usernames)
				.retrieve()
				.body(new ParameterizedTypeReference<List<String>>() {
				}));
	}

	/** Also takes everyone out of it. */
	public void deleteUserGroup(String id) {
		withToken((Function<String, Void>) token -> {
			restClient.delete()
					.uri("/internal/user-groups/{id}", id)
					.header(TOKEN_HEADER, token)
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	/** The OIDC clients, by client ID. */
	public List<ProgramDto> listPrograms() {
		return withToken(token -> restClient.get()
				.uri("/internal/programs")
				.header(TOKEN_HEADER, token)
				.retrieve()
				.body(new ParameterizedTypeReference<List<ProgramDto>>() {
				}));
	}

	public ProgramResultDto addProgram(ProgramDto program) {
		return postProgram("/internal/programs", program);
	}

	/** Leaves one that already exists as it is. Returns the id to use on this server. */
	public ProgramResultDto importProgram(ProgramDto program) {
		return postProgram("/internal/programs-import", program);
	}

	private ProgramResultDto postProgram(String uri, ProgramDto program) {
		return withToken(token -> restClient.post()
				.uri(uri)
				.header(TOKEN_HEADER, token)
				.body(program)
				.retrieve()
				.body(ProgramResultDto.class));
	}

	public ProgramResultDto changeProgram(String id, ProgramDto program) {
		return withToken(token -> restClient.put()
				.uri("/internal/programs/{id}", id)
				.header(TOKEN_HEADER, token)
				.body(program)
				.retrieve()
				.body(ProgramResultDto.class));
	}

	public void deleteProgram(String id) {
		withToken((Function<String, Void>) token -> {
			restClient.delete()
					.uri("/internal/programs/{id}", id)
					.header(TOKEN_HEADER, token)
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}

	/** Every non-admin User with their password hash -- for a configuration export. */
	public List<UserExportDto> exportUsers() {
		return withToken(token -> restClient.get()
				.uri("/internal/users-export")
				.header(TOKEN_HEADER, token)
				.retrieve()
				.body(new ParameterizedTypeReference<List<UserExportDto>>() {
				}));
	}

	/** Creates a User from a configuration export, or replaces an existing one's password hash. */
	public UserResultDto importUser(UserExportDto user) {
		return withToken(token -> restClient.post()
				.uri("/internal/users-import")
				.header(TOKEN_HEADER, token)
				.body(user)
				.retrieve()
				.body(UserResultDto.class));
	}

	public void deleteUser(String username) {
		withToken((Function<String, Void>) token -> {
			restClient.delete()
					.uri("/internal/users/{username}", username)
					.header(TOKEN_HEADER, token)
					.retrieve()
					.toBodilessEntity();
			return null;
		});
	}
}
