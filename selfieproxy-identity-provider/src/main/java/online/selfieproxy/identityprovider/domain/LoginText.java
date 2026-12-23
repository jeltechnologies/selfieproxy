package online.selfieproxy.identityprovider.domain;

/**
 * Everything a visitor reads on the login and logged-out pages, in one language. The name of the server
 * follows welcome and "Selfie Proxy" follows protectedBy. An empty text is replaced by the English one.
 */
public record LoginText(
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

	LoginText withoutGaps(LoginText english) {
		return new LoginText(or(welcome, english.welcome), or(usernameLabel, english.usernameLabel),
				or(passwordLabel, english.passwordLabel), or(rememberMeLabel, english.rememberMeLabel),
				or(loginButtonLabel, english.loginButtonLabel), or(invalidLogin, english.invalidLogin),
				or(accountDisabled, english.accountDisabled), or(tooManyAttempts, english.tooManyAttempts),
				or(loggedOut, english.loggedOut), or(loginAgainLabel, english.loginAgainLabel),
				or(protectedBy, english.protectedBy));
	}

	private static String or(String text, String english) {
		return text == null || text.isBlank() ? english : text;
	}
}
