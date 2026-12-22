package online.selfieproxy.identityprovider.internalapi.dto;

import java.util.Map;

/** Either username or email may be blank, not both: a blank username becomes the email. */
public record CreateUserRequestDto(String username, String password, String confirmPassword, String firstName,
		String lastName, String email, Map<String, Object> attributes) {
}
