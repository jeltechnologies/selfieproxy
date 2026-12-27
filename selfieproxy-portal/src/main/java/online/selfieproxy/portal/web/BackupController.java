package online.selfieproxy.portal.web;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import online.selfieproxy.portal.config.BoringProxyProperties;
import online.selfieproxy.portal.domain.AuthException;
import online.selfieproxy.portal.domain.BackupManifest;
import online.selfieproxy.portal.domain.BackupService;
import online.selfieproxy.portal.domain.DomainService;
import online.selfieproxy.portal.domain.DomainValidator;
import online.selfieproxy.portal.domain.HomelabCopiesService;
import online.selfieproxy.portal.domain.WebAuthMethod;
import online.selfieproxy.portal.domain.Server;
import online.selfieproxy.portal.domain.LocalWebsite;
import online.selfieproxy.portal.domain.RestoreDiff;
import online.selfieproxy.portal.domain.RestoreResult;
import online.selfieproxy.portal.domain.RestoreSelection;

import jakarta.servlet.http.HttpServletResponse;

/**
 * "Backup configuration" (<code>/export-configuration</code>) and "Restore configuration"
 * (<code>/import-configuration</code>) pages, reached from the Settings dropdown --
 * download a ZIP covering a chosen subset of Homelabs, Servers (the underlying Java type is
 * still Server/"exposed servers" internally), and Local Websites (config + content), and import
 * from one. The underlying domain types keep the shorter "backup"/"restore" naming -- see
 * BackupService for the actual logic and selfieproxy-portal/CLAUDE.md's "Backup and restore"
 * section for the full product behavior.
 */
@Controller
public class BackupController {

	private static final DateTimeFormatter FILENAME_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm");

	private static final String DOMAIN_OVERRIDE_PREFIX = "domain__";

	private final BackupService backupService;
	private final BoringProxyProperties boringProxyProperties;
	private final DomainService domainService;
	private final HomelabCopiesService homelabCopiesService;

	public BackupController(BackupService backupService, BoringProxyProperties boringProxyProperties,
			DomainService domainService, HomelabCopiesService homelabCopiesService) {
		this.backupService = backupService;
		this.boringProxyProperties = boringProxyProperties;
		this.domainService = domainService;
		this.homelabCopiesService = homelabCopiesService;
	}

	/** Export configuration page: flat Homelabs/Exposed Apps/Local Websites checkbox lists over live server state, everything pre-checked, submitting a GET to /export-configuration/download. */
	@GetMapping("/export-configuration")
	public String page(Model model) {
		model.addAttribute("manifest", backupService.buildManifest(ZoneOffset.UTC));
		model.addAttribute("homelabCopies", homelabCopiesService.overview());
		return "backup";
	}

	/**
	 * Streams the configuration export ZIP, filtered down to the homelabs/servers/localWebsites
	 * the export page's checkboxes selected. GET is fine here despite the "no GET for
	 * state-changing actions" convention elsewhere in this codebase -- creating an export
	 * reads live state, it doesn't change any. The filename's timestamp, and the manifest's
	 * own createdAt field, use the browser's local time, not the server's: backup.js reads
	 * Intl.DateTimeFormat().resolvedOptions().timeZone and sets it on a hidden tz form field,
	 * and tz is validated as a real zone id before use, falling back to UTC otherwise -- never
	 * trusted beyond that parse.
	 */
	@GetMapping("/export-configuration/download")
	public void download(@RequestParam(required = false) String tz,
			@RequestParam(required = false) List<String> homelabs,
			@RequestParam(required = false) List<String> servers,
			@RequestParam(required = false) List<String> localWebsites,
			@RequestParam(required = false) List<String> users,
			HttpServletResponse response) throws IOException {
		ZoneId zone = resolveZone(tz);
		String timestamp = ZonedDateTime.now(zone).format(FILENAME_TIMESTAMP);
		String safeDomain = boringProxyProperties.primaryDomain().replaceAll("[^A-Za-z0-9.-]", "_");
		String filename = "selfieproxy-config-export-" + safeDomain + "-" + timestamp + ".zip";
		response.setContentType("application/zip");
		response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
		RestoreSelection selection = new RestoreSelection(nullToEmpty(homelabs), nullToEmpty(servers),
				nullToEmpty(localWebsites), Map.of(), nullToEmpty(users));
		backupService.writeBackup(response.getOutputStream(), zone, selection);
	}

	/** Import configuration page: upload form, plus any errors/result flashed back from the staging/apply flow below. */
	@GetMapping("/import-configuration")
	public String restorePage(Model model) {
		model.addAttribute("mode", MODE_MERGE);
		return "restore";
	}

	@PostMapping("/import-configuration/stage")
	public String stage(@RequestParam("backupZip") MultipartFile backupZip,
			@RequestParam(name = "mode", defaultValue = MODE_MERGE) String mode, Model model) throws IOException {
		if (backupZip.isEmpty()) {
			model.addAttribute("errors", List.of("Choose a configuration export ZIP file to upload."));
			model.addAttribute("mode", mode);
			return "restore";
		}
		String stagingId;
		try {
			stagingId = backupService.stageRestore(backupZip.getInputStream());
		} catch (IllegalArgumentException e) {
			model.addAttribute("errors", List.of(e.getMessage()));
			model.addAttribute("mode", mode);
			return "restore";
		}
		BackupManifest manifest = backupService.readStagedManifest(stagingId);
		if (manifest.hasEncryptedCredentials()) {
			return "redirect:/import-configuration/" + stagingId + "/agent-key?mode=" + normalizeMode(mode);
		}
		return "redirect:" + afterKeyUrl(stagingId, manifest, mode);
	}

	@GetMapping("/import-configuration/{stagingId}/agent-key")
	public String agentKeyStep(@PathVariable String stagingId,
			@RequestParam(name = "mode", defaultValue = MODE_MERGE) String mode, Model model) {
		BackupManifest manifest = backupService.readStagedManifest(stagingId);
		model.addAttribute("stagingId", stagingId);
		model.addAttribute("mode", normalizeMode(mode));
		model.addAttribute("skipUrl", afterKeyUrl(stagingId, manifest, mode));
		return "restore-agent-key";
	}

	@PostMapping("/import-configuration/{stagingId}/agent-key")
	public String unlockCredentials(@PathVariable String stagingId,
			@RequestParam(name = "agentKeyFile", required = false) MultipartFile agentKeyFile,
			@RequestParam(name = "mode", defaultValue = MODE_MERGE) String mode, Model model) throws IOException {
		String error = null;
		if (agentKeyFile == null || agentKeyFile.isEmpty()) {
			error = "Choose the agent key file, or click Skip.";
		} else if (agentKeyFile.getSize() > 4096) {
			error = "This is not an agent key.";
		} else {
			try {
				backupService.unlockCredentials(stagingId, new String(agentKeyFile.getBytes(), StandardCharsets.UTF_8));
			} catch (IllegalArgumentException e) {
				error = e.getMessage();
			}
		}
		if (error != null) {
			model.addAttribute("errors", List.of(error));
			return agentKeyStep(stagingId, mode, model);
		}
		return "redirect:" + afterKeyUrl(stagingId, backupService.readStagedManifest(stagingId), mode);
	}

	@GetMapping("/import-configuration/{stagingId}/replace")
	public String replaceStep(@PathVariable String stagingId, Model model) {
		model.addAttribute("stagingId", stagingId);
		model.addAttribute("manifest", backupService.readStagedManifest(stagingId));
		return "restore-replace";
	}

	@PostMapping("/import-configuration/{stagingId}/replace")
	public String replace(@PathVariable String stagingId, RedirectAttributes redirectAttributes) {
		redirectAttributes.addFlashAttribute("importResult", backupService.replaceAll(stagingId));
		return "redirect:/homelabs";
	}

	private static final String MODE_MERGE = "merge";
	private static final String MODE_REPLACE = "replace";

	private static String normalizeMode(String mode) {
		return MODE_REPLACE.equals(mode) ? MODE_REPLACE : MODE_MERGE;
	}

	private String afterKeyUrl(String stagingId, BackupManifest manifest, String mode) {
		if (MODE_REPLACE.equals(mode)) {
			return "/import-configuration/" + stagingId + "/replace";
		}
		return "/import-configuration/" + stagingId + "/" + firstStep(manifest);
	}

	/** Wizard step (homelabs): every homelab in the staged manifest, New/Existing against live agents, unchecked until the admin actively picks one. Skipped entirely (see firstStep/nextStep) when the export has no homelabs. */
	@GetMapping("/import-configuration/{stagingId}/homelabs")
	public String homelabsStep(@PathVariable String stagingId, Model model) {
		BackupManifest manifest = backupService.readStagedManifest(stagingId);
		RestoreDiff diff = backupService.diffManifest(manifest);
		model.addAttribute("manifest", manifest);
		model.addAttribute("stagingId", stagingId);
		model.addAttribute("existingHomelabs", diff.existingHomelabs());
		addWizardNav(model, "homelabs", stagingId, manifest, List.of(), List.of(), List.of());
		return "restore-homelabs";
	}

	/** Wizard step (users): non-admin Users from the export, New/Existing against the identity provider. Skipped when the export has none. */
	@GetMapping("/import-configuration/{stagingId}/users")
	public String usersStep(@PathVariable String stagingId,
			@RequestParam(required = false) List<String> homelabs, Model model) {
		BackupManifest manifest = backupService.readStagedManifest(stagingId);
		RestoreDiff diff = backupService.diffManifest(manifest);
		List<String> selectedHomelabs = nullToEmpty(homelabs);
		model.addAttribute("manifest", manifest);
		model.addAttribute("stagingId", stagingId);
		model.addAttribute("selectedHomelabs", selectedHomelabs);
		model.addAttribute("existingUsers", diff.existingUsers());
		addWizardNav(model, "users", stagingId, manifest, selectedHomelabs, List.of(), List.of());
		return "restore-users";
	}

	/** Wizard step (servers): carries the homelab/user selections forward as hidden fields; its own servers are unchecked on every render. Skipped when the export has no servers. */
	@GetMapping("/import-configuration/{stagingId}/servers")
	public String serversStep(@PathVariable String stagingId,
			@RequestParam(required = false) List<String> homelabs,
			@RequestParam(required = false) List<String> users, Model model) {
		BackupManifest manifest = backupService.readStagedManifest(stagingId);
		RestoreDiff diff = backupService.diffManifest(manifest);
		List<String> selectedHomelabs = nullToEmpty(homelabs);
		List<String> selectedUsers = nullToEmpty(users);
		model.addAttribute("manifest", manifest);
		model.addAttribute("stagingId", stagingId);
		model.addAttribute("selectedHomelabs", selectedHomelabs);
		model.addAttribute("selectedUsers", selectedUsers);
		model.addAttribute("existingServers", diff.existingServerFqdns());
		model.addAttribute("domains", domainService.allDomains());
		model.addAttribute("missingDomains", missingDomains(manifest));
		model.addAttribute("targetDomainByFqdn", targetDomainsForServers(manifest));
		addWizardNav(model, "servers", stagingId, manifest, selectedHomelabs, selectedUsers, List.of());
		return "restore-servers";
	}

	/** Wizard step (local websites): carries homelabs + exposed servers (+ the exposed servers step's own domain choices) forward; its own local websites are unchecked on every render. Skipped when the export has no local websites. */
	@GetMapping("/import-configuration/{stagingId}/local-websites")
	public String localWebsitesStep(@PathVariable String stagingId,
			@RequestParam(required = false) List<String> homelabs,
			@RequestParam(required = false) List<String> users,
			@RequestParam(required = false) List<String> servers,
			@RequestParam Map<String, String> allParams, Model model) {
		BackupManifest manifest = backupService.readStagedManifest(stagingId);
		RestoreDiff diff = backupService.diffManifest(manifest);
		List<String> selectedHomelabs = nullToEmpty(homelabs);
		List<String> selectedUsers = nullToEmpty(users);
		List<String> selectedServers = nullToEmpty(servers);
		model.addAttribute("manifest", manifest);
		model.addAttribute("stagingId", stagingId);
		model.addAttribute("selectedHomelabs", selectedHomelabs);
		model.addAttribute("selectedUsers", selectedUsers);
		model.addAttribute("selectedServers", selectedServers);
		model.addAttribute("existingLocalWebsites", diff.existingLocalWebsiteFqdns());
		model.addAttribute("domains", domainService.allDomains());
		model.addAttribute("missingDomains", missingDomains(manifest));
		model.addAttribute("targetDomainByFqdn", targetDomainsForSites(manifest));
		model.addAttribute("carriedDomainOverrides", domainOverrides(allParams));
		addWizardNav(model, "local-websites", stagingId, manifest, selectedHomelabs, selectedUsers, selectedServers);
		return "restore-local-websites";
	}

	/** Wizard's last step: read-only summary of everything selected across whichever category steps weren't skipped, plus the final "cannot be undone" confirmation before Finish applies it. */
	@GetMapping("/import-configuration/{stagingId}/overview")
	public String overviewStep(@PathVariable String stagingId,
			@RequestParam(required = false) List<String> homelabs,
			@RequestParam(required = false) List<String> users,
			@RequestParam(required = false) List<String> servers,
			@RequestParam(required = false) List<String> localWebsites,
			@RequestParam Map<String, String> allParams, Model model) {
		BackupManifest manifest = backupService.readStagedManifest(stagingId);
		RestoreDiff diff = backupService.diffManifest(manifest);
		List<String> selectedHomelabs = nullToEmpty(homelabs);
		List<String> selectedUsers = nullToEmpty(users);
		List<String> selectedServers = nullToEmpty(servers);
		List<String> selectedLocalWebsites = nullToEmpty(localWebsites);
		Map<String, String> overrides = domainOverrides(allParams);
		model.addAttribute("manifest", manifest);
		model.addAttribute("stagingId", stagingId);
		model.addAttribute("selectedHomelabs", selectedHomelabs);
		model.addAttribute("selectedUsers", selectedUsers);
		model.addAttribute("selectedServers", selectedServers);
		model.addAttribute("selectedLocalWebsites", selectedLocalWebsites);
		model.addAttribute("existingHomelabs", diff.existingHomelabs());
		model.addAttribute("existingUsers", diff.existingUsers());
		model.addAttribute("existingServers", diff.existingServerFqdns());
		model.addAttribute("existingLocalWebsites", diff.existingLocalWebsiteFqdns());
		model.addAttribute("carriedDomainOverrides", overrides);
		model.addAttribute("domainsToAdd", backupService.domainsToAdd(manifest,
				new RestoreSelection(selectedHomelabs, selectedServers, selectedLocalWebsites, overrides, selectedUsers)));
		model.addAttribute("credentialsByFqdn", credentialStatuses(manifest));
		addWizardNav(model, "overview", stagingId, manifest, selectedHomelabs, selectedUsers, selectedServers);
		return "restore-overview";
	}

	@PostMapping("/import-configuration/{stagingId}/apply")
	public String apply(@PathVariable String stagingId,
			@RequestParam(required = false) List<String> homelabs,
			@RequestParam(required = false) List<String> users,
			@RequestParam(required = false) List<String> servers,
			@RequestParam(required = false) List<String> localWebsites,
			@RequestParam Map<String, String> allParams,
			RedirectAttributes redirectAttributes) {
		RestoreSelection selection = new RestoreSelection(nullToEmpty(homelabs), nullToEmpty(servers),
				nullToEmpty(localWebsites), domainOverrides(allParams), nullToEmpty(users));
		RestoreResult result = backupService.applyRestore(stagingId, selection);
		redirectAttributes.addFlashAttribute("importResult", result);
		return "redirect:/homelabs";
	}

	/** Per-item default target domain: the ZIP's own domain if it's still registered on this server, else the primary domain -- same fallback rule for both categories below. */
	private Map<String, String> targetDomainsForServers(BackupManifest manifest) {
		return manifest.servers().stream()
				.collect(Collectors.toMap(Server::fqdn, server -> defaultTargetDomain(server.domain())));
	}

	private Map<String, String> targetDomainsForSites(BackupManifest manifest) {
		return manifest.localWebsites().stream()
				.collect(Collectors.toMap(LocalWebsite::fqdn, site -> defaultTargetDomain(site.domain())));
	}

	/**
	 * The ZIP's own domain, even when this server doesn't have it yet -- the import adds it (see
	 * BackupService.addMissingDomains), so a restore onto a fresh server keeps every item on its
	 * original domain. Falls back to the primary domain only for a name that isn't a valid domain.
	 */
	private String defaultTargetDomain(String zipDomain) {
		return DomainValidator.isValid(zipDomain) || domainService.exists(zipDomain) ? zipDomain : domainService.primaryDomain();
	}

	/** Domains used in the ZIP that this server doesn't have -- offered in the per-item picker as "(will be added)". */
	private Set<String> missingDomains(BackupManifest manifest) {
		Set<String> missing = new TreeSet<>();
		manifest.servers().forEach(server -> missing.add(server.domain()));
		manifest.localWebsites().forEach(site -> missing.add(site.domain()));
		missing.removeIf(domain -> domain == null || !DomainValidator.isValid(domain) || domainService.exists(domain));
		return missing;
	}

	/** One line per protected protocol of each Server, for the Overview step: whether its credential came back from the agent key. */
	private Map<String, List<CredentialStatus>> credentialStatuses(BackupManifest manifest) {
		Map<String, List<CredentialStatus>> result = new HashMap<>();
		for (Server server : manifest.servers()) {
			List<CredentialStatus> statuses = new ArrayList<>();
			if (server.hasWeb() && server.web().authMethodOrDefault() == WebAuthMethod.BASIC) {
				statuses.add(new CredentialStatus("Web basic authentication password", BackupService.isStagedCredential(server.web().basicPassword())));
			}
			if (server.hasWeb() && server.web().authMethodOrDefault() == WebAuthMethod.TOKEN) {
				statuses.add(new CredentialStatus("Web API key", BackupService.isStagedCredential(server.web().tokenValue())));
			}
			if (server.hasWeb()) {
				for (AuthException exception : server.web().authExceptionsOrEmpty()) {
					if (exception.authMethodOrDefault() == WebAuthMethod.BASIC) {
						statuses.add(new CredentialStatus("Web basic authentication password of " + exception.path(),
								BackupService.isStagedCredential(exception.basicPassword())));
					}
					if (exception.authMethodOrDefault() == WebAuthMethod.TOKEN) {
						statuses.add(new CredentialStatus("Web API key of " + exception.path(),
								BackupService.isStagedCredential(exception.tokenValue())));
					}
				}
			}
			if (server.hasTerminal()) {
				statuses.add(new CredentialStatus("Terminal password", BackupService.isStagedCredential(server.terminal().encryptedSecret())));
			}
			if (server.hasRemoteDesktop()) {
				statuses.add(new CredentialStatus("Remote desktop password", BackupService.isStagedCredential(server.remoteDesktop().encryptedSecret())));
			}
			result.put(server.fqdn(), statuses);
		}
		return result;
	}

	public record CredentialStatus(String label, boolean restored) {
	}

	/** Every request param named domain__&lt;fqdn&gt; (the per-item domain <select>s on the exposed-servers/local-websites steps), keyed back to the bare fqdn -- carried forward as hidden fields step to step (see restore-local-websites.html/restore-overview.html) since the wizard otherwise stays stateless. */
	private Map<String, String> domainOverrides(Map<String, String> allParams) {
		return allParams.entrySet().stream()
				.filter(e -> e.getKey().startsWith(DOMAIN_OVERRIDE_PREFIX))
				.collect(Collectors.toMap(e -> e.getKey().substring(DOMAIN_OVERRIDE_PREFIX.length()), Map.Entry::getValue));
	}

	@PostMapping("/import-configuration/{stagingId}/cancel")
	public String cancel(@PathVariable String stagingId) {
		backupService.cancelStaged(stagingId);
		return "redirect:/import-configuration";
	}

	/** An unknown/expired staging id (eg. a stale bookmark, or a double-submit after apply already cleaned it up) lands back on /import-configuration with an explanation instead of a stack trace. */
	@ExceptionHandler(IllegalArgumentException.class)
	public String staleStaging(IllegalArgumentException e, RedirectAttributes redirectAttributes) {
		redirectAttributes.addFlashAttribute("errors", List.of(e.getMessage()));
		return "redirect:/import-configuration";
	}

	private ZoneId resolveZone(String tz) {
		if (tz == null || tz.isBlank()) {
			return ZoneOffset.UTC;
		}
		try {
			return ZoneId.of(tz);
		} catch (DateTimeException e) {
			return ZoneOffset.UTC;
		}
	}

	private List<String> nullToEmpty(List<String> list) {
		return list != null ? list : List.of();
	}

	/** The review wizard's category steps, in the fixed order they're always shown in when present at all -- see firstStep/nextStep/previousStep/stepNumber below. */
	private static final List<String> CATEGORY_STEPS = List.of("homelabs", "users", "servers", "local-websites");

	private boolean stepHasItems(String step, BackupManifest manifest) {
		return switch (step) {
			case "homelabs" -> !manifest.homelabs().isEmpty();
			case "users" -> !manifest.usersOrEmpty().isEmpty();
			case "servers" -> !manifest.servers().isEmpty();
			case "local-websites" -> !manifest.localWebsites().isEmpty();
			default -> throw new IllegalArgumentException(step);
		};
	}

	/** The first non-empty category step, or "overview" if the staged export has nothing in any category -- what stage() redirects to right after upload. */
	private String firstStep(BackupManifest manifest) {
		for (String step : CATEGORY_STEPS) {
			if (stepHasItems(step, manifest)) {
				return step;
			}
		}
		return "overview";
	}

	/** The next non-empty category step after from, or "overview" once none remain -- an empty category is skipped entirely rather than shown with nothing to select. */
	private String nextStep(String from, BackupManifest manifest) {
		for (int i = CATEGORY_STEPS.indexOf(from) + 1; i < CATEGORY_STEPS.size(); i++) {
			if (stepHasItems(CATEGORY_STEPS.get(i), manifest)) {
				return CATEGORY_STEPS.get(i);
			}
		}
		return "overview";
	}

	/** The previous non-empty category step before from, or null if every earlier category was empty -- on the effectively-first category step, the template renders Previous as a submit to the existing cancel-form instead of a link, since going further back means abandoning the current staged file (only one file can be staged at a time) and returning to the upload step. */
	private String previousStep(String from, BackupManifest manifest) {
		int start = "overview".equals(from) ? CATEGORY_STEPS.size() - 1 : CATEGORY_STEPS.indexOf(from) - 1;
		for (int i = start; i >= 0; i--) {
			if (stepHasItems(CATEGORY_STEPS.get(i), manifest)) {
				return CATEGORY_STEPS.get(i);
			}
		}
		return null;
	}

	/** 1-based position of step in the wizard, counting the upload step, every non-empty category step, and the overview step -- what each step's "Step N of ..." label shows. */
	private int stepNumber(String step, BackupManifest manifest) {
		if ("overview".equals(step)) {
			return totalSteps(manifest);
		}
		int number = 2;
		for (String candidate : CATEGORY_STEPS) {
			if (candidate.equals(step)) {
				return number;
			}
			if (stepHasItems(candidate, manifest)) {
				number++;
			}
		}
		throw new IllegalArgumentException(step);
	}

	/** Upload + every non-empty category step + overview -- varies with what's actually in the staged export, per the user's request that the wizard not show steps with nothing to review. */
	private int totalSteps(BackupManifest manifest) {
		long presentCategories = CATEGORY_STEPS.stream().filter(step -> stepHasItems(step, manifest)).count();
		return (int) (2 + presentCategories);
	}

	/** Builds a step's URL, including only the query params that step actually needs to carry forward (homelabs for exposed-servers/local-websites, servers for local-websites only) -- used for Previous links, which unlike the Next/Finish forms have no hidden fields of their own to carry state. */
	private String stepUrl(String stagingId, String step, List<String> homelabs, List<String> users, List<String> servers) {
		StringBuilder url = new StringBuilder("/import-configuration/").append(stagingId).append('/').append(step);
		List<String> params = new ArrayList<>();
		if ("users".equals(step) || "servers".equals(step) || "local-websites".equals(step)) {
			for (String homelab : homelabs) {
				params.add("homelabs=" + URLEncoder.encode(homelab, StandardCharsets.UTF_8));
			}
		}
		if ("servers".equals(step) || "local-websites".equals(step)) {
			for (String user : users) {
				params.add("users=" + URLEncoder.encode(user, StandardCharsets.UTF_8));
			}
		}
		if ("local-websites".equals(step)) {
			for (String server : servers) {
				params.add("servers=" + URLEncoder.encode(server, StandardCharsets.UTF_8));
			}
		}
		if (!params.isEmpty()) {
			url.append('?').append(String.join("&", params));
		}
		return url.toString();
	}

	/**
	 * Adds stepNumber/totalSteps (for the "Step N of ..." subtitle), nextUrl (absent on the
	 * overview step, which has Finish instead of Next), and previousUrl (null when nothing earlier
	 * applies, in which case the template hides the Previous button) to model for currentStep.
	 * selectedHomelabs/selectedServers are exactly what currentStep itself received as incoming
	 * query params -- enough to rebuild any earlier step's URL, since a step never needs its own
	 * category's selection to link backward to an earlier step.
	 */
	private void addWizardNav(Model model, String currentStep, String stagingId, BackupManifest manifest,
			List<String> selectedHomelabs, List<String> selectedUsers, List<String> selectedServers) {
		model.addAttribute("stepNumber", stepNumber(currentStep, manifest));
		model.addAttribute("totalSteps", totalSteps(manifest));
		if (!"overview".equals(currentStep)) {
			model.addAttribute("nextUrl", "/import-configuration/" + stagingId + "/" + nextStep(currentStep, manifest));
		}
		String previous = previousStep(currentStep, manifest);
		model.addAttribute("previousUrl", previous == null ? null : stepUrl(stagingId, previous, selectedHomelabs, selectedUsers, selectedServers));
	}
}
