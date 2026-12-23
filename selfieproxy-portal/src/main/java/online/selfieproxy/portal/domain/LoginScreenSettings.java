package online.selfieproxy.portal.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Branding for selfieproxy-identity-provider's login/change-password/logged-out pages.
 * Written here, read by that module's own mirrored, read-only LoginScreenSettingsStore over the
 * shared /data volume -- same idiom as TerminalSettingsStore.
 *
 * backgroundLightFilename/backgroundDarkFilename name a file under
 * data/selfieproxy/login-screen/ (e.g. "background-light.png"), or are null when no image has
 * been uploaded for that mode -- managed only by LoginScreenImageStore, never by
 * LoginScreenController's own text-field save.
 *
 * title was replaced by a name per server (WebConfig.loginPageName). It is ignored so that a
 * configuration export made before that can still be imported.
 */
@JsonIgnoreProperties("title")
public record LoginScreenSettings(
		boolean logoEnabled,
		String slogan,
		String usernameLabel,
		String passwordLabel,
		String loginButtonLabel,
		String rememberMeLabel,
		boolean footerEnabled,
		String backgroundLightFilename,
		String backgroundDarkFilename) {

	public static final String DEFAULT_SLOGAN = "Self host the homelab to the internet - simple and sweet";
	public static final String DEFAULT_USERNAME_LABEL = "User name or email";
	public static final String DEFAULT_PASSWORD_LABEL = "Password";
	public static final String DEFAULT_LOGIN_BUTTON_LABEL = "Log in";
	public static final String DEFAULT_REMEMBER_ME_LABEL = "Remember me";

	public static LoginScreenSettings defaults() {
		return new LoginScreenSettings(true, DEFAULT_SLOGAN, DEFAULT_USERNAME_LABEL,
				DEFAULT_PASSWORD_LABEL, DEFAULT_LOGIN_BUTTON_LABEL, DEFAULT_REMEMBER_ME_LABEL, true, null, null);
	}
}
