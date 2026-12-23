package online.selfieproxy.identityprovider.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.domain.LoginPages;

/**
 * Streams the background images of the login pages, which selfieproxy-portal stores on the shared /data
 * volume. Public, like the login page itself; only images that a login page uses can be requested.
 */
@RestController
public class LoginPageAssetController {

	private final LoginPages loginPages;

	public LoginPageAssetController(LoginPages loginPages) {
		this.loginPages = loginPages;
	}

	@GetMapping("/login-page/{id}/background/{mode}")
	public ResponseEntity<byte[]> background(@PathVariable String id, @PathVariable String mode) throws IOException {
		Path file = loginPages.background(id, mode);
		if (file == null) {
			return ResponseEntity.notFound().build();
		}
		String contentType = Files.probeContentType(file);
		return ResponseEntity.ok()
				.contentType(contentType != null ? MediaType.parseMediaType(contentType) : MediaType.APPLICATION_OCTET_STREAM)
				.body(Files.readAllBytes(file));
	}
}
