package online.selfieproxy.identityprovider.internalapi;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.domain.LoginLanguages;
import online.selfieproxy.identityprovider.internalapi.dto.LoginLanguageDto;

/** The languages that are part of Selfie Proxy, for the portal's Languages page. Reachable like InternalUsersController. */
@RestController
public class InternalLoginLanguagesController {

	private final LoginLanguages languages;

	public InternalLoginLanguagesController(LoginLanguages languages) {
		this.languages = languages;
	}

	@GetMapping("/internal/login-languages")
	public List<LoginLanguageDto> list() {
		return languages.builtIn().stream().map(l -> new LoginLanguageDto(l.name(), l.locales())).toList();
	}
}
