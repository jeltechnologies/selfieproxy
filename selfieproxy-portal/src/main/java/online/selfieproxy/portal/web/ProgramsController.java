package online.selfieproxy.portal.web;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.portal.config.BoringProxyProperties;
import online.selfieproxy.portal.domain.LoginPageStore;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.ServerStore;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.ProgramDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
import online.selfieproxy.portal.security.NetworkServiceCredentialCipher;

/**
 * The "OIDC clients" Settings-menu page: other programs that let their users log in here, called Program internally. They live in
 * selfieproxy-identity-provider, which can't read the encrypted client secret it keeps for this page. The same fields are in a dialog on
 * the edit page of a server.
 */
@Controller
public class ProgramsController {

	private final IdentityProviderClient identityProviderClient;
	private final NetworkServiceCredentialCipher credentialCipher;
	private final BoringProxyProperties boringProxyProperties;
	private final ServerStore serverStore;
	private final LoginPageStore loginPageStore;

	public ProgramsController(IdentityProviderClient identityProviderClient, NetworkServiceCredentialCipher credentialCipher,
			BoringProxyProperties boringProxyProperties, ServerStore serverStore, LoginPageStore loginPageStore) {
		this.identityProviderClient = identityProviderClient;
		this.credentialCipher = credentialCipher;
		this.boringProxyProperties = boringProxyProperties;
		this.serverStore = serverStore;
		this.loginPageStore = loginPageStore;
	}

	/** The type and serviceLogin of a ProgramDto. The most common one first, which is also the default. */
	public enum SoftwareType {
		SERVER("server-side web applications", "Authorization code with client secret", "WEBSITE", false),
		BROWSER("mobile and JavaScript applications", "Authorization code with Proof Key for Code Exchange (PKCE), without client secret", "BROWSER", false),
		SERVICE("microservices and background jobs", "Client credentials", "SERVICE", false),
		SERVER_AND_SERVICE("server-side web applications that also run background jobs",
				"Authorization code with client secret, and client credentials", "WEBSITE", true);

		private final String software;
		private final String flow;
		private final String type;
		private final boolean serviceLogin;

		SoftwareType(String software, String flow, String type, boolean serviceLogin) {
			this.software = software;
			this.flow = flow;
			this.type = type;
			this.serviceLogin = serviceLogin;
		}

		public String label() {
			return flow + ". Most common for " + software;
		}

		/** The standard name of how it logs in. */
		public String flow() {
			return flow;
		}

		static SoftwareType of(ProgramDto program) {
			return switch (program.type()) {
				case "BROWSER" -> BROWSER;
				case "SERVICE" -> SERVICE;
				default -> program.serviceLogin() ? SERVER_AND_SERVICE : SERVER;
			};
		}
	}

	/** An empty secret keeps the current one. */
	public record ProgramForm(SoftwareType softwareType, String clientId, String secret, List<String> redirectUris,
			List<String> postLogoutUris, List<String> groups, String loginPageId, String loginPageName) {

		/** Every address in the primary domain: a wildcard doesn't include the domain itself. */
		static ProgramForm forNew(String primaryDomain) {
			return new ProgramForm(null, "", "", List.of("https://*." + primaryDomain + "/*", "https://" + primaryDomain + "/*"),
					null, null, null, null);
		}

		public ProgramForm {
			softwareType = softwareType == null ? SoftwareType.SERVER : softwareType;
			redirectUris = addresses(redirectUris);
			postLogoutUris = addresses(postLogoutUris);
			groups = groups == null ? List.of() : groups;
		}
	}

	public record ListItem(String id, String clientId, String flow) {
	}

	/** What the other software may ask for, as in DiscoveryController of the identity provider. users: only for a client with users. */
	public record Address(String id, String label, String url, boolean users) {
	}

	public record Option(String id, String label, boolean selected) {
	}

	@GetMapping("/oidc-clients")
	public String list(Model model) {
		model.addAttribute("clients", identityProviderClient.listPrograms().stream()
				.map(client -> new ListItem(client.id(), client.clientId(), SoftwareType.of(client).flow()))
				.toList());
		return "oidc-clients";
	}

	@GetMapping("/oidc-clients/new")
	public String newProgram(Model model) {
		return form(model, null, ProgramForm.forNew(boringProxyProperties.primaryDomain()), null);
	}

	@PostMapping("/oidc-clients/new")
	public String add(@ModelAttribute ProgramForm form, Model model) {
		ProgramResultDto result = identityProviderClient.addProgram(program(form));
		return result.error() == null ? "redirect:/oidc-clients" : form(model, null, form, result.error());
	}

	/** New in the dialog on the edit page of a server. */
	@PostMapping("/oidc-clients/dialog")
	@ResponseBody
	public ProgramResultDto addInDialog(@ModelAttribute ProgramForm form) {
		return identityProviderClient.addProgram(program(form));
	}

	@GetMapping("/oidc-clients/{id}/edit")
	public String editProgram(@PathVariable String id, Model model, HttpServletResponse response) throws IOException {
		Optional<ProgramDto> found = existing(id, response);
		if (found.isEmpty()) {
			return null;
		}
		ProgramDto program = found.get();
		return form(model, program, storedForm(program), null);
	}

	@PostMapping("/oidc-clients/{id}/edit")
	public String change(@PathVariable String id, @ModelAttribute ProgramForm form, Model model, HttpServletResponse response) throws IOException {
		Optional<ProgramDto> program = existing(id, response);
		if (program.isEmpty()) {
			return null;
		}
		ProgramResultDto result = identityProviderClient.changeProgram(id, program(form));
		return result.error() == null ? "redirect:/oidc-clients" : form(model, program.get(), form, result.error());
	}

	/** Only asked for when it has to be shown or copied. */
	@GetMapping("/oidc-clients/{id}/secret")
	public ResponseEntity<String> secret(@PathVariable String id) {
		String encrypted = identityProviderClient.listPrograms().stream().filter(p -> p.id().equals(id)).findFirst()
				.map(ProgramDto::encryptedSecret).orElse(null);
		if (encrypted == null) {
			return ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build();
		}
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.TEXT_PLAIN).body(credentialCipher.decrypt(encrypted));
	}

	@PostMapping("/oidc-clients/{id}/delete")
	public String remove(@PathVariable String id, Model model, HttpServletResponse response) throws IOException {
		String usedBy = serverUsing(id);
		if (usedBy != null) {
			Optional<ProgramDto> program = existing(id, response);
			return program.isEmpty() ? null
					: form(model, program.get(), storedForm(program.get()), "This client can't be removed: " + usedBy + " uses it.");
		}
		identityProviderClient.deleteProgram(id);
		return "redirect:/oidc-clients";
	}

	/** The domain of a server that uses this client, null without one. */
	private String serverUsing(String id) {
		return serverStore.values().stream()
				.filter(server -> server.hasWeb() && server.web().ssoLogins().stream().anyMatch(auth -> id.equals(auth.oidcClientId())))
				.map(Server::fqdn).sorted().findFirst().orElse(null);
	}

	private static ProgramForm storedForm(ProgramDto program) {
		return new ProgramForm(SoftwareType.of(program), program.clientId(), "",
				program.redirectUris(), program.postLogoutUris(), program.groups(), program.loginPageId(), program.loginPageName());
	}

	private ProgramDto program(ProgramForm form) {
		String secret = form.secret() == null || form.secret().isBlank() ? null : form.secret().trim();
		return new ProgramDto(null, form.clientId(), form.softwareType().type, form.softwareType().serviceLogin, secret, null,
				secret == null ? null : credentialCipher.encrypt(secret), form.redirectUris(), form.postLogoutUris(),
				form.groups(),
				// Null, the Default login page, if it was removed while this page was open.
				loginPageStore.find(form.loginPageId()) == null ? null : form.loginPageId(), form.loginPageName());
	}

	private static List<String> addresses(List<String> submitted) {
		return submitted == null ? List.of() : submitted.stream().map(String::trim).filter(address -> !address.isEmpty()).toList();
	}

	private String form(Model model, ProgramDto program, ProgramForm form, String error) {
		addFields(model, program, form, identityProviderClient.listUserGroups(), boringProxyProperties);
		model.addAttribute("loginPages", loginPageStore.list());
		model.addAttribute("isNew", program == null);
		model.addAttribute("originalClientId", program == null ? "" : program.clientId());
		model.addAttribute("error", error);
		return "edit-oidc-client";
	}

	/** What fragments/oidc-client.html needs besides loginPages, here and in the dialog on the edit page of a server. */
	static void addFields(Model model, ProgramDto program, ProgramForm form, List<UserGroupDto> groups, BoringProxyProperties properties) {
		model.addAttribute("client", form);
		model.addAttribute("clientGroups", groups.stream()
				.map(group -> new Option(group.id(), group.name(), form.groups().contains(group.id())))
				.toList());
		model.addAttribute("softwareTypes", SoftwareType.values());
		String issuer = "https://" + properties.authSubdomain() + "." + properties.primaryDomain();
		model.addAttribute("addresses", List.of(
				new Address("issuer", "Issuer", issuer, false),
				new Address("discovery", "Discovery", issuer + "/.well-known/openid-configuration", false),
				new Address("authorization", "Authorization", issuer + "/authorize", true),
				new Address("token", "Token", issuer + "/token", false),
				new Address("userinfo", "User info", issuer + "/userinfo", true),
				new Address("jwks", "Keys (JWKS)", issuer + "/jwks.json", false),
				new Address("logout", "Logout", issuer + "/logout", true)));
		model.addAttribute("id", program == null ? null : program.id());
		model.addAttribute("hasSecret", program != null && program.secretHash() != null);
		model.addAttribute("canShowSecret", program != null && program.encryptedSecret() != null);
	}

	private Optional<ProgramDto> existing(String id, HttpServletResponse response) throws IOException {
		Optional<ProgramDto> program = identityProviderClient.listPrograms().stream().filter(p -> p.id().equals(id)).findFirst();
		if (program.isEmpty()) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "Unknown OIDC client.");
		}
		return program;
	}
}
