package online.selfieproxy.identityprovider.internalapi.dto;

import java.util.List;
import java.util.Map;

/** Either username or email may be blank, not both: a blank username becomes the email. */
public record CreateUserRequestDto(String username, String password, String confirmPassword, String firstName,
		String lastName, String email, Map<String, Object> attributes, List<String> groups) {

	public CreateUserRequestDto(String username, String password, String confirmPassword, String firstName,
			String lastName, String email, Map<String, Object> attributes) {
		this(username, password, confirmPassword, firstName, lastName, email, attributes, null);
	}
}
