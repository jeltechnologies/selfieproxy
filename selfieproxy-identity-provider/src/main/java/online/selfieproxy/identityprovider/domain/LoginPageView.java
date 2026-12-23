package online.selfieproxy.identityprovider.domain;

/**
 * What a login page looks like for one visitor: its texts are in one language and nothing has to be
 * looked up any more. name is that of the server, the URLs are null without a background image.
 */
public record LoginPageView(
		String language,
		String direction,
		boolean logoEnabled,
		boolean footerEnabled,
		String name,
		LoginText text,
		String backgroundLightUrl,
		String backgroundDarkUrl) {

	public String heading() {
		return text.welcome() + " " + name;
	}

	/** The CSS variables style.css takes the background images from; light or dark is up to the browser. */
	public String backgroundStyle() {
		return (backgroundLightUrl == null ? "" : "--login-bg-light:url(" + backgroundLightUrl + ");")
				+ (backgroundDarkUrl == null ? "" : "--login-bg-dark:url(" + backgroundDarkUrl + ");");
	}
}
