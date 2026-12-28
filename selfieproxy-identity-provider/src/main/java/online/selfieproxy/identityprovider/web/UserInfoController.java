package online.selfieproxy.identityprovider.web;

import java.util.Map;
import java.util.Optional;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.domain.TokenMinter;

/** Who the user of an access token is, for an OIDC client that asks instead of reading its tokens. */
@RestController
public class UserInfoController {

	private final TokenMinter tokenMinter;

	public UserInfoController(TokenMinter tokenMinter) {
		this.tokenMinter = tokenMinter;
	}

	@RequestMapping(value = {"/userinfo", KeycloakPaths.USERINFO}, method = {RequestMethod.GET, RequestMethod.POST})
	public ResponseEntity<Map<String, Object>> userInfo(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestParam(value = "access_token", required = false) String formToken) {
		String token = authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
				? authorization.substring(7).trim() : formToken;
		Optional<Map<String, Object>> user = token == null ? Optional.empty() : tokenMinter.userInfo(token);
		if (user.isEmpty()) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
					.header(HttpHeaders.WWW_AUTHENTICATE, token == null ? "Bearer" : "Bearer error=\"invalid_token\"")
					.build();
		}
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(user.get());
	}
}
