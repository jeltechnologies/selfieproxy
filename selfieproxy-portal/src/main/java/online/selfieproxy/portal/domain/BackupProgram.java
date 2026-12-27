package online.selfieproxy.portal.domain;

import java.util.List;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.annotation.JsonInclude;

import online.selfieproxy.portal.identityprovider.dto.ProgramDto;

/**
 * An OIDC client as carried in a configuration export, see ProgramDto. With secretHash it can log in with the same client secret
 * after any restore. encryptedSecret is only for showing that secret, and is treated like the credentials of a Server: only in an
 * automatic copy, encrypted to the agent key.
 */
public record BackupProgram(String id, String clientId, String type, boolean serviceLogin, String secretHash,
		@JsonInclude(JsonInclude.Include.NON_NULL) String encryptedSecret,
		List<String> redirectUris, List<String> postLogoutUris, List<String> groups,
		String loginPageId, String loginPageName) {

	static BackupProgram of(ProgramDto program) {
		return new BackupProgram(program.id(), program.clientId(), program.type(), program.serviceLogin(), program.secretHash(),
				program.encryptedSecret(), program.redirectUris(), program.postLogoutUris(), program.groups(), program.loginPageId(),
				program.loginPageName());
	}

	BackupProgram mapSecret(UnaryOperator<String> transform) {
		return new BackupProgram(id, clientId, type, serviceLogin, secretHash,
				encryptedSecret == null ? null : transform.apply(encryptedSecret), redirectUris, postLogoutUris, groups, loginPageId, loginPageName);
	}

	List<String> groupsOrEmpty() {
		return groups == null ? List.of() : groups;
	}
}
