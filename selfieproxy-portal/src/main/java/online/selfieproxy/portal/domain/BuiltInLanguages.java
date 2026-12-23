package online.selfieproxy.portal.domain;

import java.util.List;

import org.springframework.stereotype.Component;

import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.LoginLanguageDto;

/**
 * The languages that are part of Selfie Proxy. They and their texts are in selfieproxy-identity-provider's
 * own login-languages.json, inside its JAR, so they only change with a new version: asked for once.
 */
@Component
public class BuiltInLanguages {

	private final IdentityProviderClient client;
	private volatile List<LoginLanguageDto> languages;

	public BuiltInLanguages(IdentityProviderClient client) {
		this.client = client;
	}

	public List<LoginLanguageDto> list() {
		if (languages == null) {
			languages = List.copyOf(client.listLoginLanguages());
		}
		return languages;
	}

	public boolean contains(String code) {
		return list().stream().anyMatch(language -> language.locales().contains(code));
	}
}
