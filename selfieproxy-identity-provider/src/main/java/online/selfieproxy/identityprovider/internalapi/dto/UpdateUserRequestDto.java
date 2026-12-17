package online.selfieproxy.identityprovider.internalapi.dto;

/**
 * currentPassword is only checked when the target is the admin row; blank newPassword/confirmNewPassword means "leave unchanged".
 * disabled: null leaves it unchanged; ignored for the admin row, which can never be disabled.
 */
public record UpdateUserRequestDto(String newUsername, String currentPassword, String newPassword,
		String confirmNewPassword, Boolean disabled) {
}
