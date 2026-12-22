package online.selfieproxy.identityprovider.internalapi.dto;

import java.util.List;
import java.util.Map;

/**
 * currentPassword is only checked when the target is the admin row; blank newPassword/confirmNewPassword means "leave unchanged".
 * disabled: null leaves it unchanged; ignored for the admin row, which can never be disabled.
 * firstName, lastName, email and attributes are ignored for the admin row too. attributes replaces all of the user's
 * attributes; null leaves them unchanged. The same goes for groups (ids). A blank newUsername becomes the email, except for the admin.
 */
public record UpdateUserRequestDto(String newUsername, String currentPassword, String newPassword,
		String confirmNewPassword, Boolean disabled, String firstName, String lastName, String email,
		Map<String, Object> attributes, List<String> groups) {

	public UpdateUserRequestDto(String newUsername, String currentPassword, String newPassword,
			String confirmNewPassword, Boolean disabled, String firstName, String lastName, String email,
			Map<String, Object> attributes) {
		this(newUsername, currentPassword, newPassword, confirmNewPassword, disabled, firstName, lastName, email, attributes, null);
	}
}
