package online.selfieproxy.identityprovider.config;

import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import online.selfieproxy.identityprovider.domain.LoginScreenSettings;
import online.selfieproxy.identityprovider.domain.LoginScreenSettingsStore;

/**
 * Injects loginScreenSettings, loginScreenBackgroundLightUrl and loginScreenBackgroundDarkUrl into
 * every page's model. Light or dark follows the browser's prefers-color-scheme (style.css), so
 * both background URLs are given and the CSS picks one.
 *
 * loginScreenSettings is the branding chosen on the portal's own Settings > Login screen page
 * (LoginScreenSettingsStore, another read-only mirror) -- slogan/labels/logo-on-off/
 * footer-on-off. The heading isn't part of it: that is siteName, see LoginPageNames. Each background URL is null when no image was uploaded for that mode --
 * backed by LoginScreenAssetController, which streams the actual file bytes.
 */
@ControllerAdvice
public class GlobalModelAttributes {

	private final LoginScreenSettingsStore loginScreenSettingsStore;

	public GlobalModelAttributes(LoginScreenSettingsStore loginScreenSettingsStore) {
		this.loginScreenSettingsStore = loginScreenSettingsStore;
	}

	@ModelAttribute("loginScreenSettings")
	public LoginScreenSettings loginScreenSettings() {
		return loginScreenSettingsStore.load();
	}

	@ModelAttribute("loginScreenBackgroundLightUrl")
	public String loginScreenBackgroundLightUrl() {
		return loginScreenSettingsStore.load().backgroundLightFilename() == null ? null : "/login-screen/background/light";
	}

	@ModelAttribute("loginScreenBackgroundDarkUrl")
	public String loginScreenBackgroundDarkUrl() {
		return loginScreenSettingsStore.load().backgroundDarkFilename() == null ? null : "/login-screen/background/dark";
	}
}
