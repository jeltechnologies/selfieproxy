package online.selfieproxy.portal.identityprovider.dto;

import java.util.Map;

/**
 * currentPassword is only checked by identity-provider when the target is the admin row; blank newPassword/confirmNewPassword means "leave unchanged".
 * disabled: null leaves it unchanged (always null for the admin row, which can't be disabled).
 * firstName, lastName, email and attributes are always null for the admin row, which has none. attributes replaces all
 * of the user's attributes; null leaves them unchanged.
 */
public record UpdateUserRequestDto(String newUsername, String currentPassword, String newPassword,
		String confirmNewPassword, Boolean disabled, String firstName, String lastName, String email,
		Map<String, Object> attributes) {
}
