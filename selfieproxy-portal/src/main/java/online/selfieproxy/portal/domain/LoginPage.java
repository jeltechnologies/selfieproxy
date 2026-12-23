package online.selfieproxy.portal.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * A login page the admin made, chosen per server (WebConfig.loginPageId). The built-in Default login
 * page isn't one of these: it can't be changed, and is simply what a server without a (known) id gets.
 * The texts aren't part of a login page but of a language, see LoginLanguageStore.
 *
 * @param id    random, also part of the background image filenames
 * @param name  unique, only shown in the portal
 * @param backgroundLightFilename a file under data/selfieproxy/login-pages/, or null -- see LoginPageImageStore
 */
public record LoginPage(
		String id,
		String name,
		boolean logoEnabled,
		boolean footerEnabled,
		String backgroundLightFilename,
		String backgroundDarkFilename) {

	public static final String DEFAULT_NAME = "Default";
	public static final int NAME_MAX_LENGTH = 100;

	public LoginPage {
		name = name == null ? "" : name.trim();
	}

	/** Everything but whether the name is still free, see LoginPageStore.nameInUse. */
	public List<String> validate() {
		List<String> errors = new ArrayList<>();
		if (name.isEmpty()) {
			errors.add("Enter a name for the login page.");
		} else if (name.length() > NAME_MAX_LENGTH) {
			errors.add("The name can be at most " + NAME_MAX_LENGTH + " characters.");
		}
		return errors;
	}

	public String backgroundFilename(String mode) {
		return "light".equals(mode) ? backgroundLightFilename : "dark".equals(mode) ? backgroundDarkFilename : null;
	}

	public LoginPage withId(String newId, String light, String dark) {
		return new LoginPage(newId, name, logoEnabled, footerEnabled, light, dark);
	}
}
