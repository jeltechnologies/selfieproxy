package online.selfieproxy.portal.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Everything a visitor reads on the login and logged-out pages, in one language. None may be empty. The
 * name of the server follows welcome, and "Selfie Proxy" follows protectedBy; neither name is a text here.
 */
public record LoginLanguageText(
		String welcome,
		String usernameLabel,
		String passwordLabel,
		String rememberMeLabel,
		String loginButtonLabel,
		String invalidLogin,
		String accountDisabled,
		String tooManyAttempts,
		String loggedOut,
		String loginAgainLabel,
		String protectedBy) {

	/** Only shown as an example. The same as in selfieproxy-identity-provider's login-languages.json. */
	public static final LoginLanguageText ENGLISH = new LoginLanguageText("Welcome to", "User name or email", "Password",
			"Remember me", "Log in", "Invalid user name or password.", "This account is disabled.",
			"Too many failed attempts. Try again later.", "You have been logged out.", "Log in again", "Protected by");

	private static final int LABEL_MAX_LENGTH = 50;
	private static final int MESSAGE_MAX_LENGTH = 200;

	/** One text on the edit page. */
	public record Field(String name, String label, int maxLength, Function<LoginLanguageText, String> text) {

		public String of(LoginLanguageText texts) {
			return text.apply(texts);
		}
	}

	private static final List<Field> FIELDS = List.of(
			new Field("welcome", "Welcome to", LABEL_MAX_LENGTH, LoginLanguageText::welcome),
			new Field("usernameLabel", "User name label", LABEL_MAX_LENGTH, LoginLanguageText::usernameLabel),
			new Field("passwordLabel", "Password label", LABEL_MAX_LENGTH, LoginLanguageText::passwordLabel),
			new Field("rememberMeLabel", "Remember me label", LABEL_MAX_LENGTH, LoginLanguageText::rememberMeLabel),
			new Field("loginButtonLabel", "Login button label", LABEL_MAX_LENGTH, LoginLanguageText::loginButtonLabel),
			new Field("invalidLogin", "Wrong user name or password", MESSAGE_MAX_LENGTH, LoginLanguageText::invalidLogin),
			new Field("accountDisabled", "Account disabled", MESSAGE_MAX_LENGTH, LoginLanguageText::accountDisabled),
			new Field("tooManyAttempts", "Too many attempts", MESSAGE_MAX_LENGTH, LoginLanguageText::tooManyAttempts),
			new Field("loggedOut", "Logged out", MESSAGE_MAX_LENGTH, LoginLanguageText::loggedOut),
			new Field("loginAgainLabel", "Log in again button", LABEL_MAX_LENGTH, LoginLanguageText::loginAgainLabel),
			new Field("protectedBy", "Protected by", LABEL_MAX_LENGTH, LoginLanguageText::protectedBy));

	public LoginLanguageText {
		welcome = trim(welcome);
		usernameLabel = trim(usernameLabel);
		passwordLabel = trim(passwordLabel);
		rememberMeLabel = trim(rememberMeLabel);
		loginButtonLabel = trim(loginButtonLabel);
		invalidLogin = trim(invalidLogin);
		accountDisabled = trim(accountDisabled);
		tooManyAttempts = trim(tooManyAttempts);
		loggedOut = trim(loggedOut);
		loginAgainLabel = trim(loginAgainLabel);
		protectedBy = trim(protectedBy);
	}

	public static LoginLanguageText empty() {
		return new LoginLanguageText(null, null, null, null, null, null, null, null, null, null, null);
	}

	/** In the order of the edit page. */
	public static List<Field> fields() {
		return FIELDS;
	}

	public List<String> validate() {
		List<String> errors = new ArrayList<>();
		for (Field field : FIELDS) {
			String text = field.of(this);
			if (text.isEmpty()) {
				errors.add("Enter a text for \"" + field.label() + "\".");
			} else if (text.length() > field.maxLength()) {
				errors.add("\"" + field.label() + "\" can be at most " + field.maxLength() + " characters.");
			}
		}
		return errors;
	}

	private static String trim(String text) {
		return text == null ? "" : text.trim();
	}
}
