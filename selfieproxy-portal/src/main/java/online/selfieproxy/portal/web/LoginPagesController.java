package online.selfieproxy.portal.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.portal.domain.LoginPage;
import online.selfieproxy.portal.domain.LoginPageImageStore;
import online.selfieproxy.portal.domain.LoginPageStore;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;

/**
 * The "Login pages" Settings-menu page. They are shown by selfieproxy-identity-provider, to visitors of the
 * servers that use them. Their texts are on the Languages page (LanguagesController).
 */
@Controller
public class LoginPagesController {

	private static final Logger log = LoggerFactory.getLogger(LoginPagesController.class);

	private final LoginPageStore store;
	private final LoginPageImageStore imageStore;
	private final ServerStore serverStore;
	private final IdentityProviderClient identityProviderClient;

	public LoginPagesController(LoginPageStore store, LoginPageImageStore imageStore, ServerStore serverStore,
			IdentityProviderClient identityProviderClient) {
		this.store = store;
		this.imageStore = imageStore;
		this.serverStore = serverStore;
		this.identityProviderClient = identityProviderClient;
	}

	/** id is null for the Default login page, which can't be edited. */
	public record LoginPageRow(String id, String name, long servers) {
	}

	@GetMapping("/login-pages")
	public String list(Model model) {
		List<LoginPage> pages = store.list();
		Map<String, String> ofClients = loginPagesOfClients();
		// A server whose login page doesn't exist uses the Default one.
		List<String> used = serverStore.values().stream()
				.filter(Server::hasWeb)
				.flatMap(server -> server.web().ssoLogins().stream()
						.map(auth -> auth.usesOidc() ? ofClients.get(auth.oidcClientId()) : auth.loginPageId())
						.map(id -> pages.stream().anyMatch(page -> page.id().equals(id)) ? id : "")
						.distinct())
				.toList();
		List<LoginPageRow> rows = new ArrayList<>();
		rows.add(new LoginPageRow(null, LoginPage.DEFAULT_NAME, count(used, "")));
		pages.forEach(page -> rows.add(new LoginPageRow(page.id(), page.name(), count(used, page.id()))));
		model.addAttribute("loginPages", rows);
		return "login-pages";
	}

	private Map<String, String> loginPagesOfClients() {
		Map<String, String> result = new HashMap<>();
		try {
			identityProviderClient.listPrograms().forEach(client -> result.put(client.id(), client.loginPageId()));
		} catch (RuntimeException e) {
			log.warn("Could not read the OIDC clients: {}", e.getMessage());
		}
		return result;
	}

	private static long count(List<String> used, String id) {
		return used.stream().filter(id::equals).count();
	}

	@GetMapping("/login-pages/new")
	public String newPage(Model model) {
		return form(model, null, new LoginPage(null, "", true, true, null, null), List.of());
	}

	@PostMapping("/login-pages/new")
	public String add(@RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "false") boolean logoEnabled,
			@RequestParam(defaultValue = "false") boolean footerEnabled,
			@RequestParam(required = false) MultipartFile backgroundLight,
			@RequestParam(required = false) MultipartFile backgroundDark, Model model) {
		return save(null, new LoginPage(null, name, logoEnabled, footerEnabled, null, null),
				backgroundLight, backgroundDark, false, false, model);
	}

	@GetMapping("/login-pages/{id}/edit")
	public String edit(@PathVariable String id, Model model, HttpServletResponse response) throws IOException {
		LoginPage page = existing(id, response);
		return page == null ? null : form(model, page, page, List.of());
	}

	@PostMapping("/login-pages/{id}/edit")
	public String update(@PathVariable String id, @RequestParam(defaultValue = "") String name,
			@RequestParam(defaultValue = "false") boolean logoEnabled, @RequestParam(defaultValue = "false") boolean footerEnabled,
			@RequestParam(required = false) MultipartFile backgroundLight,
			@RequestParam(required = false) MultipartFile backgroundDark,
			@RequestParam(defaultValue = "false") boolean removeBackgroundLight,
			@RequestParam(defaultValue = "false") boolean removeBackgroundDark, Model model, HttpServletResponse response)
			throws IOException {
		LoginPage existing = existing(id, response);
		if (existing == null) {
			return null;
		}
		return save(existing, new LoginPage(id, name, logoEnabled, footerEnabled, existing.backgroundLightFilename(),
				existing.backgroundDarkFilename()), backgroundLight, backgroundDark,
				removeBackgroundLight, removeBackgroundDark, model);
	}

	@PostMapping("/login-pages/{id}/delete")
	public String remove(@PathVariable String id, HttpServletResponse response) throws IOException {
		LoginPage page = existing(id, response);
		if (page == null) {
			return null;
		}
		store.delete(id);
		serverStore.removeLoginPage(id);
		imageStore.remove(page.backgroundLightFilename());
		imageStore.remove(page.backgroundDarkFilename());
		return "redirect:/login-pages";
	}

	/** For the preview on the edit page: visitors get the images from selfieproxy-identity-provider. */
	@GetMapping("/login-pages/{id}/background/{mode}")
	public ResponseEntity<byte[]> background(@PathVariable String id, @PathVariable String mode) throws IOException {
		LoginPage page = store.find(id);
		Path file = page == null ? null : imageStore.find(page.backgroundFilename(mode));
		if (file == null) {
			return ResponseEntity.notFound().build();
		}
		String contentType = Files.probeContentType(file);
		return ResponseEntity.ok()
				.contentType(contentType != null ? MediaType.parseMediaType(contentType) : MediaType.APPLICATION_OCTET_STREAM)
				.body(Files.readAllBytes(file));
	}

	/** existing is null when adding. */
	private String save(LoginPage existing, LoginPage page, MultipartFile light, MultipartFile dark,
			boolean removeLight, boolean removeDark, Model model) {
		List<String> errors = new ArrayList<>(page.validate());
		if (store.nameInUse(page.name(), page.id())) {
			errors.add("There already is a login page named \"" + page.name() + "\".");
		}
		List<MultipartFile> images = Stream.of(light, dark).filter(Objects::nonNull).filter(image -> !image.isEmpty()).toList();
		if (!images.stream().allMatch(LoginPageImageStore::isSupported)) {
			errors.add("Unsupported image type. Use PNG, JPEG, GIF, or WEBP.");
		}
		if (!errors.isEmpty()) {
			if (!images.isEmpty()) {
				errors.add("Nothing was saved. Choose the background image again.");
			}
			return form(model, existing, page, errors);
		}
		String id = page.id() == null ? LoginPageStore.newId() : page.id();
		store.save(page.withId(id,
				background(id, "light", light, removeLight, page.backgroundLightFilename()),
				background(id, "dark", dark, removeDark, page.backgroundDarkFilename())));
		return "redirect:/login-pages";
	}

	private String background(String id, String mode, MultipartFile image, boolean remove, String current) {
		if (image != null && !image.isEmpty()) {
			return imageStore.save(id, mode, image, current);
		}
		if (remove) {
			imageStore.remove(current);
			return null;
		}
		return current;
	}

	private String form(Model model, LoginPage existing, LoginPage page, List<String> errors) {
		model.addAttribute("isNew", existing == null);
		model.addAttribute("originalName", existing == null ? "" : existing.name());
		model.addAttribute("loginPage", page);
		model.addAttribute("errors", errors);
		return "edit-login-page";
	}

	private LoginPage existing(String id, HttpServletResponse response) throws IOException {
		LoginPage page = store.find(id);
		if (page == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "Unknown login page.");
		}
		return page;
	}
}
