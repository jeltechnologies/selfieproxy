package online.selfieproxy.identityprovider.domain;

import java.util.List;

import org.passay.DefaultPasswordValidator;
import org.passay.PasswordData;
import org.passay.PasswordValidator;
import org.passay.ValidationResult;
import org.passay.data.EnglishCharacterData;
import org.passay.resolver.PropertiesMessageResolver;
import org.passay.rule.CharacterRule;
import org.passay.rule.LengthRule;
import org.passay.rule.WhitespaceRule;
import org.springframework.stereotype.Component;

/**
 * Shared password-strength rules, used by ChangePasswordController's forced
 * first-login flow and InternalUsersController's add-user/edit-user handlers --
 * deliberately without a symbol-character requirement (those cause problems
 * on international keyboard layouts).
 */
@Component
public class PasswordPolicy {

	// The admin can reach the portal, the console and every homelab. The minlength attributes in
	// this module's change-password.html (admin only) and the portal's edit-user.html must match.
	private static final PasswordValidator ADMIN = validator(12);
	private static final PasswordValidator USER = validator(10);

	private static PasswordValidator validator(int minimumLength) {
		return new DefaultPasswordValidator(
				new PropertiesMessageResolver(),
				new LengthRule(minimumLength, 128),
				new CharacterRule(EnglishCharacterData.UpperCase, 1),
				new CharacterRule(EnglishCharacterData.LowerCase, 1),
				new CharacterRule(EnglishCharacterData.Digit, 1),
				new WhitespaceRule());
	}

	/** Returns validation error messages for newPassword, or an empty list if it's acceptable to set. */
	public List<String> validate(String newPassword, String confirmNewPassword, boolean isAdmin) {
		if (!newPassword.equals(confirmNewPassword)) {
			return List.of("New password and confirmation do not match.");
		}
		ValidationResult result = (isAdmin ? ADMIN : USER).validate(new PasswordData(newPassword));
		return result.isValid() ? List.of() : result.getMessages();
	}
}
