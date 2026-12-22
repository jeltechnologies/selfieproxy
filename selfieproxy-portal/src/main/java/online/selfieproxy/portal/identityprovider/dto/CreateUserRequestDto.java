package online.selfieproxy.portal.identityprovider.dto;

import java.util.List;
import java.util.Map;

/** Either username or email may be blank, not both: identity-provider uses the email as the username then. */
public record CreateUserRequestDto(String username, String password, String confirmPassword, String firstName,
		String lastName, String email, Map<String, Object> attributes, List<String> groups) {
}
