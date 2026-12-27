package online.selfieproxy.portal.domain;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.boringproxy.BoringProxyException;
import online.selfieproxy.portal.boringproxy.dto.CreateTunnelRequestDto;
import online.selfieproxy.portal.boringproxy.dto.TunnelDto;
import online.selfieproxy.portal.config.BackupProperties;
import online.selfieproxy.portal.config.BoringProxyProperties;
import online.selfieproxy.portal.config.SitesWebserverProperties;
import online.selfieproxy.portal.config.ThisServerAgentProperties;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.ProgramDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserExportDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserSummaryDto;
import online.selfieproxy.portal.security.AgentKeyCrypto;
import online.selfieproxy.portal.security.NetworkServiceCredentialCipher;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds and applies whole-server backups covering Homelabs, Servers, and
 * Local Websites (config + actual content files) -- see selfieproxy-portal/CLAUDE.md's "Backup and
 * restore" section for the full product behavior and the deliberate exclusions (agent secrets,
 * identity-provider admin account). A Server's Terminal/RemoteDesktop credentials are
 * excluded too, for the same host-specific-secret reason: they're encrypted with a key that never
 * leaves this server (see NetworkServiceCredentialCipher), so an exported ciphertext would be
 * undecryptable on a different one -- buildManifest strips both credential slots
 * (Server.withoutSecrets) while keeping the rest of the server, including each slot's username, so
 * the admin only has to re-enter the password once per protocol after an import (see
 * ConsoleConnectController) rather than losing the whole config. Reads serverStore.values()
 * directly rather than deriving from live boringproxy tunnels -- see ServerStore's own javadoc
 * on why that store is the sole source of truth for the Application list now.
 */
@Component
public class BackupService {

	private static final Logger log = LoggerFactory.getLogger(BackupService.class);

	private static final String OWNER = "admin";
	private static final String MANIFEST_ENTRY = "manifest.json";
	private static final String LOCAL_WEBSITES_PREFIX = "local-websites/";
	private static final String LOGIN_PAGE_IMAGES_PREFIX = "login-pages/";
	/** boringproxy's certificate files (CertificateFiles JSON), age-encrypted to the agent key -- only in a homelab's automatic copy. */
	private static final String CERTIFICATES_ENTRY = "certificates.age";
	/** The same JSON in a staging directory, re-encrypted with this server's own key once the agent key unlocked it. */
	private static final String STAGED_CERTIFICATES_ENTRY = "certificates.staged";
	/** boringproxy's own error text for deleting a tunnel that's already gone -- see BoringProxyException, mirrors LocalWebsiteController.deleteTunnelIgnoringMissing. */
	private static final String TUNNEL_MISSING_MESSAGE = "Tunnel doesn't exist";
	/**
	 * Marks a credential in a staged manifest that stageRestore already re-encrypted with this
	 * server's own NetworkServiceCredentialCipher, using the agent key the admin uploaded -- the key
	 * itself is used once, at upload, and never stored. Any other value left in a staged manifest is
	 * dropped on apply.
	 */
	private static final String STAGED_LOCAL_PREFIX = "local:";
	/** Same wait ServerController/LocalWebsiteController already use between deleting and recreating a tunnel. */
	private static final long TUNNEL_RECREATE_WAIT_MS = 2000;

	// Same bespoke camelCase mapper convention as ServerStore/LocalWebsiteStore --
	// this is an internal persistence format, not a REST DTO, so it doesn't need the
	// globally-configured snake_case naming strategy.
	private final ObjectMapper objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.enable(SerializationFeature.INDENT_OUTPUT)
			.build();

	private final BoringProxyClient boringProxyClient;
	private final TunnelMapper tunnelMapper;
	private final BoringProxyProperties boringProxyProperties;
	private final ServerStore serverStore;
	private final HiddenTunnelFqdnAssigner fqdnAssigner;
	private final LocalWebsiteStore localWebsiteStore;
	private final StaticSiteProvisioner staticSiteProvisioner;
	private final SitesWebserverProperties sitesWebserverProperties;
	private final ThisServerAgentProperties thisServerAgentProperties;
	private final TerminalSettingsStore terminalSettingsStore;
	private final LoginPageStore loginPageStore;
	private final LoginLanguageStore loginLanguageStore;
	private final BuiltInLanguages builtInLanguages;
	private final LoginPageImageStore loginPageImageStore;
	private final Path stagingRoot;
	private final IdentityProviderClient identityProviderClient;
	private final NetworkServiceCredentialCipher credentialCipher;
	private final DomainService domainService;
	private final DomainStore domainStore;

	public BackupService(BoringProxyClient boringProxyClient, TunnelMapper tunnelMapper,
			BoringProxyProperties boringProxyProperties, ServerStore serverStore,
			HiddenTunnelFqdnAssigner fqdnAssigner, LocalWebsiteStore localWebsiteStore,
			StaticSiteProvisioner staticSiteProvisioner, SitesWebserverProperties sitesWebserverProperties,
			ThisServerAgentProperties thisServerAgentProperties,
			TerminalSettingsStore terminalSettingsStore, LoginPageStore loginPageStore,
			LoginLanguageStore loginLanguageStore,
			BuiltInLanguages builtInLanguages,
			BackupProperties backupProperties,
			LoginPageImageStore loginPageImageStore,
			IdentityProviderClient identityProviderClient,
			NetworkServiceCredentialCipher credentialCipher, DomainService domainService, DomainStore domainStore) {
		this.boringProxyClient = boringProxyClient;
		this.tunnelMapper = tunnelMapper;
		this.boringProxyProperties = boringProxyProperties;
		this.serverStore = serverStore;
		this.fqdnAssigner = fqdnAssigner;
		this.localWebsiteStore = localWebsiteStore;
		this.staticSiteProvisioner = staticSiteProvisioner;
		this.sitesWebserverProperties = sitesWebserverProperties;
		this.thisServerAgentProperties = thisServerAgentProperties;
		this.terminalSettingsStore = terminalSettingsStore;
		this.loginPageStore = loginPageStore;
		this.loginLanguageStore = loginLanguageStore;
		this.builtInLanguages = builtInLanguages;
		this.loginPageImageStore = loginPageImageStore;
		this.stagingRoot = Path.of(backupProperties.restoreStagingPath());
		this.identityProviderClient = identityProviderClient;
		this.credentialCipher = credentialCipher;
		this.domainService = domainService;
		this.domainStore = domainStore;
	}

	/**
	 * Builds the manifest from live state, keeps only what selection picked, and streams
	 * manifest.json + every selected Local Website's content into out as one ZIP. zone is the
	 * browser's local timezone (see BackupController), used only for the manifest's informational
	 * createdAt field.
	 */
	public void writeBackup(OutputStream out, ZoneId zone, RestoreSelection selection) throws IOException {
		writeZip(out, filterManifest(buildManifest(zone), selection));
	}

	/**
	 * The automatic copy a homelab agent downloads once a day for disaster recovery (see
	 * InternalBackupController): everything, unfiltered, with every credential -- Web Basic
	 * password / token, Terminal and Remote Desktop secret -- decrypted from this server's own key
	 * and encrypted to the agent's public key (recipient) instead of being stripped. Only the
	 * agent's private key, which never leaves the homelab, can read them back -- see
	 * AgentKeyCrypto and stageRestore.
	 */
	public void writeAgentBackup(OutputStream out, String recipient) throws IOException {
		writeAgentBackup(out, recipient, false);
	}

	public void writeAgentBackup(OutputStream out, String recipient, boolean includeLocalWebsiteFiles) throws IOException {
		BackupManifest stripped = buildManifest(ZoneOffset.UTC);
		List<Server> servers = serverStore.values().stream()
				.map(server -> server.mapSecrets(secret -> AgentKeyCrypto.encrypt(credentialCipher.decrypt(secret), recipient)))
				.sorted(Comparator.comparing(server -> server.subdomain() == null ? "" : server.subdomain()))
				.toList();
		writeZip(out, new BackupManifest(stripped.version(), stripped.createdAt(), stripped.sourcePrimaryDomain(),
				stripped.homelabs(), servers, stripped.localWebsites(), stripped.terminalSettings(),
				stripped.loginPages(), stripped.users(), AgentKeyCrypto.keyId(recipient), stripped.userGroups(), stripped.loginLanguages(),
				exportPrograms(secret -> encryptForAgent(secret, recipient))), includeLocalWebsiteFiles,
				encryptedCertificates(recipient));
	}

	/** A secret that can't be read any more must not stop the copy: the program can still log in with it after a restore. */
	private String encryptForAgent(String secret, String recipient) {
		try {
			return AgentKeyCrypto.encrypt(credentialCipher.decrypt(secret), recipient);
		} catch (RuntimeException e) {
			log.warn("A client secret can't be read, so it can't be shown after restoring this configuration copy: {}", e.getMessage());
			return null;
		}
	}

	/** A restore that has the certificates skips asking the CA for every domain again. A copy without them still restores, just slower. */
	private String encryptedCertificates(String recipient) {
		try {
			Map<String, String> files = boringProxyClient.exportCertificates();
			if (files == null || files.isEmpty()) {
				return null;
			}
			return AgentKeyCrypto.encrypt(objectMapper.writeValueAsString(files), recipient);
		} catch (Exception e) {
			log.warn("Configuration copy made without certificates: {}", e.getMessage());
			return null;
		}
	}

	private void writeZip(OutputStream out, BackupManifest manifest) throws IOException {
		writeZip(out, manifest, true, null);
	}

	private void writeZip(OutputStream out, BackupManifest manifest, boolean includeLocalWebsiteFiles,
			String encryptedCertificates) throws IOException {
		try (ZipOutputStream zip = new ZipOutputStream(out)) {
			zip.putNextEntry(new ZipEntry(MANIFEST_ENTRY));
			zip.write(objectMapper.writeValueAsBytes(manifest));
			zip.closeEntry();

			if (encryptedCertificates != null) {
				zip.putNextEntry(new ZipEntry(CERTIFICATES_ENTRY));
				zip.write(encryptedCertificates.getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
			}

			if (includeLocalWebsiteFiles) {
				for (LocalWebsite site : manifest.localWebsites()) {
					String fqdn = site.fqdn();
					staticSiteProvisioner.writeEntries(fqdn, LOCAL_WEBSITES_PREFIX + fqdn + "/", zip);
				}
			}

			writeLoginPageImages(manifest, zip);
		}
	}

	private void writeLoginPageImages(BackupManifest manifest, ZipOutputStream zip) throws IOException {
		for (LoginPage page : manifest.loginPagesOrEmpty()) {
			for (String filename : Arrays.asList(page.backgroundLightFilename(), page.backgroundDarkFilename())) {
				Path file = loginPageImageStore.find(filename);
				if (file != null) {
					zip.putNextEntry(new ZipEntry(LOGIN_PAGE_IMAGES_PREFIX + filename));
					Files.copy(file, zip);
					zip.closeEntry();
				}
			}
		}
	}

	/** Every Homelab except "This Server" -- same filter ServerController.homelabs()/DashboardController already apply. */
	private List<String> homelabNames() {
		return boringProxyClient.listAgents().keySet().stream()
				.filter(name -> !thisServerAgentProperties.agentName().equals(name))
				.sorted()
				.toList();
	}

	/** The full manifest built from live server state -- also used by BackupController to list what's available on the backup selection page (see filterManifest). */
	public BackupManifest buildManifest(ZoneId zone) {
		List<Server> servers = serverStore.values().stream()
				.map(Server::withoutSecrets)
				.sorted(Comparator.comparing(server -> server.subdomain() == null ? "" : server.subdomain()))
				.toList();

		String createdAt = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MILLIS).toString();
		return new BackupManifest(BackupManifest.CURRENT_VERSION, createdAt,
				boringProxyProperties.primaryDomain(), homelabNames(), servers, localWebsiteStore.list(),
				terminalSettingsStore.load(), loginPageStore.list(), exportUsers(), null, exportUserGroups(), loginLanguageStore.list(),
				exportPrograms(secret -> null));
	}

	private List<BackupUser> exportUsers() {
		return identityProviderClient.exportUsers().stream()
				.map(user -> new BackupUser(user.username(), user.passwordHash(), user.disabled(), user.legacyPasswordHash(),
						user.firstName(), user.lastName(), user.email(), user.attributes(), user.groups(), user.id()))
				.toList();
	}

	private List<BackupProgram> exportPrograms(UnaryOperator<String> secrets) {
		return identityProviderClient.listPrograms().stream().map(program -> BackupProgram.of(program).mapSecret(secrets)).toList();
	}

	private List<BackupUserGroup> exportUserGroups() {
		return identityProviderClient.listUserGroups().stream()
				.map(group -> new BackupUserGroup(group.id(), group.name()))
				.toList();
	}

	public String stageRestore(InputStream zipData) throws IOException {
		String stagingId = UUID.randomUUID().toString();
		Path dir = stagingRoot.resolve(stagingId);
		Files.createDirectories(dir);
		try {
			ZipUtils.extract(zipData, dir);
			Files.deleteIfExists(dir.resolve(STAGED_CERTIFICATES_ENTRY));
			BackupManifest manifest = readManifest(dir);
			writeManifest(dir, mapSecrets(manifest, secret -> AgentKeyCrypto.isEncrypted(secret) ? secret : null));
		} catch (IOException | RuntimeException e) {
			deleteStagingQuietly(dir);
			throw e;
		}
		return stagingId;
	}

	public String stageRestore(InputStream zipData, String agentKeyText) throws IOException {
		String stagingId = stageRestore(zipData);
		if (agentKeyText != null && !agentKeyText.isBlank()) {
			try {
				unlockCredentials(stagingId, agentKeyText);
			} catch (IOException | RuntimeException e) {
				cancelStaged(stagingId);
				throw e;
			}
		}
		return stagingId;
	}

	public void unlockCredentials(String stagingId, String agentKeyText) throws IOException {
		String identity = agentKeyText == null ? null : AgentKeyCrypto.extractIdentity(agentKeyText);
		if (identity == null) {
			throw new IllegalArgumentException("This is not an agent key.");
		}
		Path dir = stagingRoot.resolve(stagingId);
		BackupManifest manifest = readManifest(dir);
		if (!manifest.hasEncryptedCredentials()) {
			return;
		}
		verifyAgentKey(manifest, identity);
		unlockCertificates(dir, identity);
		UnaryOperator<String> transform = secret -> {
			if (!AgentKeyCrypto.isEncrypted(secret)) {
				return secret;
			}
			try {
				return STAGED_LOCAL_PREFIX + credentialCipher.encrypt(AgentKeyCrypto.decrypt(secret, identity));
			} catch (GeneralSecurityException e) {
				throw new IllegalArgumentException(WRONG_KEY_MESSAGE, e);
			}
		};
		writeManifest(dir, mapSecrets(manifest, transform));
	}

	private void unlockCertificates(Path dir, String identity) throws IOException {
		Path encrypted = dir.resolve(CERTIFICATES_ENTRY);
		if (!Files.exists(encrypted)) {
			return;
		}
		String json;
		try {
			json = AgentKeyCrypto.decrypt(Files.readString(encrypted, StandardCharsets.UTF_8).trim(), identity);
		} catch (GeneralSecurityException e) {
			throw new IllegalArgumentException(WRONG_KEY_MESSAGE, e);
		}
		Files.writeString(dir.resolve(STAGED_CERTIFICATES_ENTRY), credentialCipher.encrypt(json), StandardCharsets.UTF_8);
		Files.delete(encrypted);
	}

	/**
	 * Hands boringproxy the staged certificates of the domains this restore is about to create
	 * tunnels for, before it creates them, so each tunnel finds its certificate in storage instead
	 * of waiting for the CA. boringproxy keeps any certificate it already has.
	 */
	private void restoreCertificates(Path stagingDir, Set<String> fqdns, List<String> failures) {
		Path staged = stagingDir.resolve(STAGED_CERTIFICATES_ENTRY);
		if (fqdns.isEmpty() || !Files.exists(staged)) {
			return;
		}
		try {
			Map<String, String> files = objectMapper.readValue(
					credentialCipher.decrypt(Files.readString(staged, StandardCharsets.UTF_8)),
					new TypeReference<Map<String, String>>() {
					});
			Map<String, String> selected = files.entrySet().stream()
					.filter(e -> {
						String[] parts = e.getKey().split("/");
						return parts.length == 4 && fqdns.contains(parts[2]);
					})
					.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
			if (!selected.isEmpty()) {
				int imported = boringProxyClient.importCertificates(selected);
				log.info("Restored {} certificate files from the configuration copy", imported);
			}
		} catch (Exception e) {
			failures.add("Certificates: " + e.getMessage());
		}
	}

	private static BackupManifest mapSecrets(BackupManifest manifest, UnaryOperator<String> transform) {
		return new BackupManifest(manifest.version(), manifest.createdAt(), manifest.sourcePrimaryDomain(),
				manifest.homelabs(), manifest.servers().stream().map(server -> server.mapSecrets(transform)).toList(), manifest.localWebsites(), manifest.terminalSettings(),
				manifest.loginPages(), manifest.users(), manifest.credentialsKeyId(), manifest.userGroups(), manifest.loginLanguages(),
				manifest.programs() == null ? null : manifest.programs().stream().map(program -> program.mapSecret(transform)).toList());
	}

	/** Tries the key on the first encrypted credential before anything else, so a wrong key gives one clear error instead of a half-staged import. */
	private void verifyAgentKey(BackupManifest manifest, String identity) {
		try {
			if (!AgentKeyCrypto.keyId(AgentKeyCrypto.recipientOf(identity)).equals(manifest.credentialsKeyId())) {
				throw new IllegalArgumentException(WRONG_KEY_MESSAGE);
			}
		} catch (GeneralSecurityException e) {
			throw new IllegalArgumentException(WRONG_KEY_MESSAGE, e);
		}
		List<String> encrypted = new ArrayList<>();
		manifest.servers().forEach(server -> server.mapSecrets(secret -> {
			if (AgentKeyCrypto.isEncrypted(secret)) {
				encrypted.add(secret);
			}
			return secret;
		}));
		if (encrypted.isEmpty()) {
			return;
		}
		try {
			AgentKeyCrypto.decrypt(encrypted.get(0), identity);
		} catch (GeneralSecurityException e) {
			throw new IllegalArgumentException(WRONG_KEY_MESSAGE, e);
		}
	}

	private static final String WRONG_KEY_MESSAGE = "This agent key does not belong to this ZIP.";

	/** Whether a credential in a staged manifest was restored from the agent key (see stageRestore) -- for the import wizard's Overview step. */
	public static boolean isStagedCredential(String secret) {
		return secret != null && secret.startsWith(STAGED_LOCAL_PREFIX);
	}

	/** A staged credential back to the plain NetworkServiceCredentialCipher ciphertext servers.json stores; anything else becomes null. */
	private static String unstageCredential(String secret) {
		return isStagedCredential(secret) ? secret.substring(STAGED_LOCAL_PREFIX.length()) : null;
	}

	private void writeManifest(Path stagingDir, BackupManifest manifest) throws IOException {
		Files.write(stagingDir.resolve(MANIFEST_ENTRY), objectMapper.writeValueAsBytes(manifest));
	}

	/** The manifest of an already-staged restore, for the picker UI. Throws IllegalArgumentException if stagingId is unknown/expired. */
	public BackupManifest readStagedManifest(String stagingId) {
		return readManifest(stagingRoot.resolve(stagingId));
	}

	/**
	 * Which items in manifest already exist on this server, for the restore wizard's
	 * per-item New/Existing status and contextual warnings -- computed against live
	 * state, same lookups doApplyRestore itself relies on (ensureHomelab's existingAgents
	 * set, serverStore/localWebsiteStore as the source of truth for what an ordinary
	 * edit would overwrite).
	 */
	public RestoreDiff diffManifest(BackupManifest manifest) {
		Set<String> existingHomelabs = new HashSet<>(boringProxyClient.listAgents().keySet());
		Set<String> existingServers = manifest.servers().stream()
				.map(Server::fqdn)
				.filter(fqdn -> serverStore.find(fqdn) != null)
				.collect(Collectors.toSet());
		Set<String> existingLocalWebsites = manifest.localWebsites().stream()
				.map(LocalWebsite::fqdn)
				.filter(fqdn -> localWebsiteStore.find(fqdn) != null)
				.collect(Collectors.toSet());
		Set<String> existingUsers = manifest.usersOrEmpty().isEmpty() ? Set.of()
				: identityProviderClient.listUsers().stream().map(UserSummaryDto::username).collect(Collectors.toSet());
		return new RestoreDiff(existingHomelabs, existingServers, existingLocalWebsites, existingUsers);
	}

	/** Keeps only the homelabs/exposed servers/local websites selection picked -- what the backup page's checkbox tree narrows a backup ZIP down to. */
	public BackupManifest filterManifest(BackupManifest manifest, RestoreSelection selection) {
		Set<String> homelabs = new HashSet<>(selection.homelabs());
		Set<String> serverFqdns = new HashSet<>(selection.serverFqdns());
		Set<String> localWebsiteFqdns = new HashSet<>(selection.localWebsiteFqdns());
		Set<String> users = new HashSet<>(selection.users());
		return new BackupManifest(manifest.version(), manifest.createdAt(), manifest.sourcePrimaryDomain(),
				manifest.homelabs().stream().filter(homelabs::contains).toList(),
				manifest.servers().stream().filter(server -> serverFqdns.contains(server.fqdn())).toList(),
				manifest.localWebsites().stream().filter(site -> localWebsiteFqdns.contains(site.fqdn())).toList(),
				manifest.terminalSettings(), manifest.loginPages(),
				manifest.usersOrEmpty().stream().filter(user -> users.contains(user.username())).toList(),
				manifest.credentialsKeyId(), manifest.userGroups(), manifest.loginLanguages(),
				manifest.programs());
	}

	/**
	 * Applies selection from a staged restore: creates missing Homelabs (always with a brand-new
	 * secret -- see class docs), then for each selected Exposed App and Local Website deletes any
	 * existing tunnel(s) at that domain and recreates them from the backup's values -- the same
	 * delete-then-recreate-with-wait pattern ServerController/LocalWebsiteController already use
	 * for an ordinary edit, just applied in bulk. Restoring an Application restores all of its
	 * enabled protocols together, atomically -- there's no partial-protocol selection in the wizard,
	 * since an Application is presented everywhere else as one logical unit. A failure on one item
	 * is recorded and does not stop the rest of the restore. The staging directory is always removed
	 * afterward.
	 */
	public RestoreResult applyRestore(String stagingId, RestoreSelection selection) {
		Path stagingDir = stagingRoot.resolve(stagingId);
		BackupManifest manifest = readManifest(stagingDir);
		try {
			return doApplyRestore(manifest, selection, stagingDir, false);
		} finally {
			deleteStagingQuietly(stagingDir);
		}
	}

	public RestoreResult replaceAll(String stagingId) {
		Path stagingDir = stagingRoot.resolve(stagingId);
		BackupManifest manifest = readManifest(stagingDir);
		try {
			List<String> failures = new ArrayList<>(removeCurrentConfiguration(manifest));
			RestoreSelection everything = new RestoreSelection(manifest.homelabs(),
					manifest.servers().stream().map(Server::fqdn).toList(),
					manifest.localWebsites().stream().map(LocalWebsite::fqdn).toList(),
					Map.of(),
					manifest.usersOrEmpty().stream().map(BackupUser::username).toList());
			RestoreResult result = doApplyRestore(manifest, everything, stagingDir, true);
			failures.addAll(result.failures());
			return new RestoreResult(result.homelabsRestored(), result.serversRestored(), result.localWebsitesRestored(),
					result.usersRestored(), result.domainsAdded(), failures);
		} finally {
			deleteStagingQuietly(stagingDir);
		}
	}

	private List<String> removeCurrentConfiguration(BackupManifest manifest) {
		List<String> failures = new ArrayList<>();
		for (Server server : serverStore.values()) {
			try {
				tunnelMapper.tunnelPlans(server, OWNER).values().forEach(plan -> boringProxyClient.deleteTunnelIfPresent(plan.fqdn()));
				tunnelMapper.portForwardingTunnelPlans(server, OWNER).forEach(plan -> boringProxyClient.deleteTunnelIfPresent(plan.fqdn()));
				serverStore.delete(server.fqdn());
			} catch (Exception e) {
				failures.add("Removing server " + server.fqdn() + ": " + e.getMessage());
			}
		}
		for (LocalWebsite site : localWebsiteStore.list()) {
			try {
				boringProxyClient.deleteTunnelIfPresent(site.fqdn());
				localWebsiteStore.delete(site.fqdn());
				staticSiteProvisioner.remove(site.fqdn());
			} catch (Exception e) {
				failures.add("Removing local website " + site.fqdn() + ": " + e.getMessage());
			}
		}
		for (SecondaryDomain domain : domainStore.list()) {
			try {
				domainStore.delete(domain.name());
			} catch (Exception e) {
				failures.add("Removing domain " + domain.name() + ": " + e.getMessage());
			}
		}
		try {
			identityProviderClient.listPrograms().forEach(program -> identityProviderClient.deleteProgram(program.id()));
		} catch (Exception e) {
			failures.add("Removing OIDC clients: " + e.getMessage());
		}
		try {
			identityProviderClient.listUsers().stream()
					.filter(user -> !user.isAdmin())
					.forEach(user -> identityProviderClient.deleteUser(user.username()));
			identityProviderClient.listUserGroups().forEach(group -> identityProviderClient.deleteUserGroup(group.id()));
		} catch (Exception e) {
			failures.add("Removing users: " + e.getMessage());
		}
		try {
			for (LoginPage page : loginPageStore.list()) {
				loginPageStore.delete(page.id());
				loginPageImageStore.remove(page.backgroundLightFilename());
				loginPageImageStore.remove(page.backgroundDarkFilename());
			}
		} catch (Exception e) {
			failures.add("Removing login pages: " + e.getMessage());
		}
		try {
			loginLanguageStore.list().keySet().forEach(loginLanguageStore::delete);
		} catch (Exception e) {
			failures.add("Removing languages: " + e.getMessage());
		}
		Set<String> keep = new HashSet<>(manifest.homelabs());
		keep.add(thisServerAgentProperties.agentName());
		for (String agent : boringProxyClient.listAgents().keySet()) {
			if (keep.contains(agent)) {
				continue;
			}
			try {
				boringProxyClient.listTokens().entrySet().stream()
						.filter(e -> agent.equals(e.getValue().agent()))
						.map(Map.Entry::getKey)
						.forEach(boringProxyClient::deleteToken);
				boringProxyClient.deleteAgent(OWNER, agent);
			} catch (Exception e) {
				failures.add("Removing homelab " + agent + ": " + e.getMessage());
			}
		}
		return failures;
	}

	/**
	 * Makes sure the user groups that the selected users and servers and the OIDC clients refer to exist, or all of them. Returns
	 * the id each has on this server: an existing group with the same name is used instead of a second one.
	 */
	private Map<String, String> importUserGroups(BackupManifest manifest, RestoreSelection selection, boolean all, List<String> failures) {
		Map<String, String> ids = new HashMap<>();
		Set<String> needed = new HashSet<>();
		manifest.usersOrEmpty().stream()
				.filter(user -> user.groups() != null && selection.users().contains(user.username()))
				.forEach(user -> needed.addAll(user.groups()));
		manifest.servers().stream()
				.filter(server -> server.hasWeb() && selection.serverFqdns().contains(server.fqdn()))
				.forEach(server -> {
					needed.addAll(server.web().groupsOrEmpty());
					server.web().authExceptionsOrEmpty().forEach(exception -> needed.addAll(exception.groupsOrEmpty()));
				});
		manifest.programsOrEmpty().forEach(program -> needed.addAll(program.groupsOrEmpty()));
		for (BackupUserGroup group : manifest.userGroupsOrEmpty()) {
			if (!all && !needed.contains(group.id())) {
				continue;
			}
			try {
				UserGroupResultDto result = identityProviderClient.importUserGroup(group.id(), group.name());
				if (result.error() == null) {
					ids.put(group.id(), result.id());
				} else {
					failures.add("User group " + group.name() + ": " + result.error());
				}
			} catch (Exception e) {
				failures.add("User group " + group.name() + ": " + e.getMessage());
			}
		}
		return ids;
	}

	/**
	 * Only adds programs: one that is already here, by id or client ID, stays as it is. Returns the id each has on this server; a server
	 * whose client couldn't be imported gets the ordinary Selfie Proxy login.
	 */
	private Map<String, String> importPrograms(BackupManifest manifest, Map<String, String> groupIds, Map<String, String> loginPageIds,
			List<String> failures) {
		Map<String, String> ids = new HashMap<>();
		for (BackupProgram program : manifest.programsOrEmpty()) {
			try {
				ProgramResultDto result = identityProviderClient.importProgram(new ProgramDto(program.id(), program.clientId(),
						program.type(), program.serviceLogin(), null, program.secretHash(), unstageCredential(program.encryptedSecret()),
						program.redirectUris(), program.postLogoutUris(), translate(program.groupsOrEmpty(), groupIds),
						loginPageIds.get(program.loginPageId()), program.loginPageName()));
				if (result.error() == null) {
					ids.put(program.id(), result.id());
				} else {
					failures.add("OIDC client " + program.clientId() + ": " + result.error());
				}
			} catch (Exception e) {
				failures.add("OIDC client " + program.clientId() + ": " + e.getMessage());
			}
		}
		return ids;
	}

	private static List<String> translate(List<String> groups, Map<String, String> ids) {
		return groups.stream().map(ids::get).filter(Objects::nonNull).distinct().toList();
	}

	/** So that changed groups apply at once, instead of at the next regular check. */
	private void endSessions(String username) {
		try {
			boringProxyClient.endSsoSessions(username);
		} catch (RuntimeException e) {
			log.warn("Could not end the sessions of {} after importing them: {}", username, e.getMessage());
		}
	}

	public void cancelStaged(String stagingId) {
		deleteStagingQuietly(stagingRoot.resolve(stagingId));
	}

	private RestoreResult doApplyRestore(BackupManifest manifest, RestoreSelection selection, Path stagingDir, boolean allUserGroups) {
		Set<String> existingAgents = new HashSet<>(boringProxyClient.listAgents().keySet());
		List<String> failures = new ArrayList<>();

		// Always applied, unconditionally -- these are single global settings, not itemized/selectable
		// like Homelabs/Apps/Local Websites below, so there's no RestoreSelection entry for them.
		if (manifest.terminalSettings() != null) {
			try {
				terminalSettingsStore.save(manifest.terminalSettings());
			} catch (Exception e) {
				failures.add("SSH console settings: " + e.getMessage());
			}
		}

		List<String> domainsAdded = addMissingDomains(manifest, selection, failures);

		Map<String, String> groupIds = importUserGroups(manifest, selection, allUserGroups, failures);
		Map<String, String> loginPageIds = importLoginPages(manifest, stagingDir, failures);
		importLoginLanguages(manifest, failures);
		Map<String, String> oidcClientIds = importPrograms(manifest, groupIds, loginPageIds, failures);

		int usersRestored = 0;
		Map<String, BackupUser> usersByName = manifest.usersOrEmpty().stream()
				.collect(Collectors.toMap(BackupUser::username, u -> u, (a, b) -> a));
		for (String username : selection.users()) {
			BackupUser user = usersByName.get(username);
			if (user == null) {
				failures.add("User " + username + ": not found in configuration export");
				continue;
			}
			try {
				UserResultDto result = identityProviderClient.importUser(new UserExportDto(user.username(), user.passwordHash(), user.disabled(),
						user.legacyPasswordHash(), user.firstName(), user.lastName(), user.email(), user.attributes(),
						user.groups() == null ? null : translate(user.groups(), groupIds), user.id()));
				if (result.success()) {
					usersRestored++;
					endSessions(username);
				} else {
					failures.add("User " + username + ": " + String.join(" ", result.errors()));
				}
			} catch (Exception e) {
				failures.add("User " + username + ": " + e.getMessage());
			}
		}

		int homelabsRestored = 0;
		for (String name : selection.homelabs()) {
			if (!DnsLabelValidator.isValid(name)) {
				failures.add("Homelab " + name + ": can only contain letters, numbers, and hyphens, and cannot start or end with a hyphen");
				continue;
			}
			try {
				if (ensureHomelab(name, existingAgents)) {
					homelabsRestored++;
				}
			} catch (Exception e) {
				failures.add("Homelab " + name + ": " + e.getMessage());
			}
		}

		Map<String, Server> appsByFqdn = manifest.servers().stream()
				.collect(Collectors.toMap(Server::fqdn, a -> a));
		int serversRestored = 0;
		List<Server> importedServers = new ArrayList<>();
		for (String fqdnKey : selection.serverFqdns()) {
			Server original = appsByFqdn.get(fqdnKey);
			if (original == null) {
				failures.add("Server " + fqdnKey + ": not found in configuration export");
				continue;
			}
			if (original.subdomain() != null && !original.subdomain().isBlank() && !DnsLabelValidator.isValid(original.subdomain())) {
				failures.add("Server " + fqdnKey + ": can only contain letters, numbers, and hyphens, and cannot start or end with a hyphen");
				continue;
			}
			try {
				ensureHomelab(original.homelabName(), existingAgents);
				String targetDomain = selection.domainOverridesByFqdn().getOrDefault(fqdnKey, original.domain());
				Server server = rebuildForDomain(original, targetDomain);
				server = server.mapUserGroups(groups -> translate(groups, groupIds)).mapLoginPages(loginPageIds::get)
						.mapOidcClient(oidcClientIds::get);
				serverStore.save(server);
				importedServers.add(server);
				serversRestored++;
			} catch (Exception e) {
				failures.add("Server " + fqdnKey + ": " + e.getMessage());
			}
		}

		Map<String, LocalWebsite> sitesByFqdn = manifest.localWebsites().stream()
				.collect(Collectors.toMap(LocalWebsite::fqdn, s -> s));

		Set<String> tunnelFqdns = new HashSet<>();
		for (Server server : importedServers) {
			tunnelMapper.tunnelPlans(server, OWNER).values().forEach(plan -> tunnelFqdns.add(plan.fqdn()));
			tunnelMapper.portForwardingTunnelPlans(server, OWNER).forEach(plan -> tunnelFqdns.add(plan.fqdn()));
		}
		for (String fqdnKey : selection.localWebsiteFqdns()) {
			LocalWebsite original = sitesByFqdn.get(fqdnKey);
			if (original != null) {
				tunnelFqdns.add(new LocalWebsite(original.label(),
						selection.domainOverridesByFqdn().getOrDefault(fqdnKey, original.domain()), original.redirectTo(),
						false).fqdn());
			}
		}
		restoreCertificates(stagingDir, tunnelFqdns, failures);

		boolean deletedAny = false;
		for (Server server : importedServers) {
			for (TunnelMapper.ProtocolTunnel plan : tunnelMapper.tunnelPlans(server, OWNER).values()) {
				deletedAny |= deleteTunnelIgnoringMissing(plan.fqdn());
			}
			for (TunnelMapper.ProtocolTunnel plan : tunnelMapper.portForwardingTunnelPlans(server, OWNER)) {
				deletedAny |= deleteTunnelIgnoringMissing(plan.fqdn());
			}
		}
		if (deletedAny) {
			sleep();
		}
		for (Server imported : importedServers) {
			try {
				createImportedServerTunnels(imported);
			} catch (Exception e) {
				failures.add("Server " + imported.fqdn() + ": " + e.getMessage());
			}
		}

		int localWebsitesRestored = 0;
		for (String fqdnKey : selection.localWebsiteFqdns()) {
			LocalWebsite original = sitesByFqdn.get(fqdnKey);
			if (original == null) {
				failures.add("Local website " + fqdnKey + ": not found in configuration export");
				continue;
			}
			if (original.label() != null && !original.label().isBlank() && !DnsLabelValidator.isValid(original.label())) {
				failures.add("Local website " + fqdnKey + ": can only contain letters, numbers, and hyphens, and cannot start or end with a hyphen");
				continue;
			}
			try {
				// demo is always forced false on import -- it's a single-server, single-bootstrap
				// concept (see LocalWebsite.demo()) that must never follow an export onto another server.
				LocalWebsite site = new LocalWebsite(original.label(),
						selection.domainOverridesByFqdn().getOrDefault(fqdnKey, original.domain()), original.redirectTo(),
						false);
				String fqdn = site.fqdn();
				if (deleteTunnelIgnoringMissing(fqdn)) {
					sleep();
				}
				boringProxyClient.createTunnelCertInBackground(toLocalWebsiteTunnelRequest(fqdn));
				staticSiteProvisioner.provision(fqdn, site.redirectTo());
				if (!site.isRedirect()) {
					restoreLocalWebsiteContent(stagingDir, fqdnKey, fqdn);
				}
				localWebsiteStore.save(site);
				localWebsitesRestored++;
			} catch (Exception e) {
				failures.add("Local website " + fqdnKey + ": " + e.getMessage());
			}
		}

		return new RestoreResult(homelabsRestored, serversRestored, localWebsitesRestored, usersRestored, domainsAdded,
				failures);
	}

	/**
	 * The domain each selected Server/Local Website will land on -- the wizard's per-item picker
	 * choice, else the item's own domain from the ZIP. Shared by doApplyRestore and the Overview step.
	 */
	public Set<String> targetDomains(BackupManifest manifest, RestoreSelection selection) {
		Set<String> serverFqdns = new HashSet<>(selection.serverFqdns());
		Set<String> siteFqdns = new HashSet<>(selection.localWebsiteFqdns());
		Set<String> domains = new LinkedHashSet<>();
		manifest.servers().stream().filter(server -> serverFqdns.contains(server.fqdn()))
				.forEach(server -> domains.add(selection.domainOverridesByFqdn().getOrDefault(server.fqdn(), server.domain())));
		manifest.localWebsites().stream().filter(site -> siteFqdns.contains(site.fqdn()))
				.forEach(site -> domains.add(selection.domainOverridesByFqdn().getOrDefault(site.fqdn(), site.domain())));
		return domains;
	}

	/** The target domains that aren't registered on this server yet -- what the import adds to the Domains page before anything else. */
	public List<String> domainsToAdd(BackupManifest manifest, RestoreSelection selection) {
		return targetDomains(manifest, selection).stream()
				.filter(domain -> domain != null && !domainService.exists(domain))
				.sorted()
				.toList();
	}

	/**
	 * Registers every domain a selected item needs that this server doesn't know yet, so it lands on
	 * its original domain -- the same thing adding it on the Domains page does: only the name is
	 * checked, never DNS (the Domains page's status column shows that afterwards).
	 */
	private List<String> addMissingDomains(BackupManifest manifest, RestoreSelection selection, List<String> failures) {
		List<String> added = new ArrayList<>();
		for (String domain : domainsToAdd(manifest, selection)) {
			String normalized = domain.trim().toLowerCase();
			if (!DomainValidator.isValid(normalized)) {
				failures.add("Domain " + domain + ": not a valid domain name");
				continue;
			}
			try {
				domainStore.save(new SecondaryDomain(normalized));
				added.add(normalized);
			} catch (Exception e) {
				failures.add("Domain " + domain + ": " + e.getMessage());
			}
		}
		return added;
	}

	/**
	 * Regenerates every hidden tunnel FQDN (Terminal/RemoteDesktop always under the primary domain,
	 * PortForwarding under targetDomain -- the Application's own, possibly just-changed domain)
	 * since each is derived from the Application's own full FQDN. exposedPort is reset to null on
	 * each -- it's recaptured from the recreated tunnel's response right after (see doApplyRestore).
	 * Credentials arrive either restored from the agent key (already re-encrypted with this
	 * server's own key by stageRestore) or empty, landing in the same "no credential yet" state a
	 * fresh add would be in.
	 */
	private Server rebuildForDomain(Server staged, String targetDomain) {
		Server original = staged.mapSecrets(BackupService::unstageCredential);
		String newServerFqdn = original.subdomain() == null || original.subdomain().isBlank()
				? targetDomain : original.subdomain() + "." + targetDomain;
		TerminalConfig terminal = original.terminal() == null ? null : new TerminalConfig(
				fqdnAssigner.assign(newServerFqdn, "terminal", boringProxyProperties.primaryDomain(), Set.of()),
				original.terminal().port(), null, original.terminal().username(), original.terminal().encryptedSecret());
		RemoteDesktopConfig remoteDesktop = original.remoteDesktop() == null ? null : new RemoteDesktopConfig(
				fqdnAssigner.assign(newServerFqdn, "remotedesktop", boringProxyProperties.primaryDomain(), Set.of()),
				original.remoteDesktop().protocol(), original.remoteDesktop().port(), null,
				original.remoteDesktop().username(), original.remoteDesktop().encryptedSecret(),
				original.remoteDesktop().ignoreCertificate());
		List<PortForwardingConfig> portForwarding = original.portForwarding() == null ? null
				: rebuildPortForwarding(original.portForwarding(), newServerFqdn, targetDomain);
		return new Server(original.subdomain(), targetDomain, original.homelabName(), original.host(),
				original.web(), terminal, remoteDesktop, portForwarding);
	}

	/** Each entry gets its own freshly-assigned fqdn under targetDomain; excludeFqdns grows as the loop proceeds so entries in the same rebuilt list can never collide with each other. */
	private List<PortForwardingConfig> rebuildPortForwarding(List<PortForwardingConfig> original, String newServerFqdn, String targetDomain) {
		Set<String> excludeFqdns = new HashSet<>();
		List<PortForwardingConfig> rebuilt = new ArrayList<>();
		for (PortForwardingConfig entry : original) {
			String fqdn = fqdnAssigner.assign(newServerFqdn, String.valueOf(entry.publicPort()), targetDomain, excludeFqdns);
			excludeFqdns.add(fqdn);
			rebuilt.add(new PortForwardingConfig(fqdn, entry.protocol(), entry.publicPort(), entry.targetPort(), entry.description()));
		}
		return rebuilt;
	}

	/** Creates the agent (with a brand-new secret) if it doesn't already exist on this server; returns whether it was created. */
	private boolean ensureHomelab(String name, Set<String> existingAgents) {
		if (existingAgents.contains(name)) {
			return false;
		}
		boringProxyClient.createAgent(OWNER, name);
		boringProxyClient.createToken(OWNER, name);
		existingAgents.add(name);
		return true;
	}

	/** The Tunnel record can already be gone (eg. restoring to a fresh server) -- don't let that block recreating it, mirrors LocalWebsiteController.deleteTunnelIgnoringMissing. */
	private void createImportedServerTunnels(Server imported) {
		Server server = serverStore.find(imported.fqdn());
		if (server == null) {
			server = imported;
		}
		Set<String> live = boringProxyClient.listTunnels().keySet();
		boolean portsChanged = false;
		for (Map.Entry<ServerProtocol, TunnelMapper.ProtocolTunnel> entry : tunnelMapper.tunnelPlans(server, OWNER).entrySet()) {
			if (live.contains(entry.getValue().fqdn())) {
				continue;
			}
			TunnelDto tunnel = boringProxyClient.createTunnelCertInBackground(entry.getValue().request());
			if (entry.getKey() == ServerProtocol.TERMINAL) {
				server = server.withTerminalExposedPort(tunnel.tunnelPort());
				portsChanged = true;
			} else if (entry.getKey() == ServerProtocol.REMOTE_DESKTOP) {
				server = server.withRemoteDesktopExposedPort(tunnel.tunnelPort());
				portsChanged = true;
			}
		}
		for (TunnelMapper.ProtocolTunnel plan : tunnelMapper.portForwardingTunnelPlans(server, OWNER)) {
			if (!live.contains(plan.fqdn())) {
				boringProxyClient.createTunnelCertInBackground(plan.request());
			}
		}
		if (portsChanged) {
			serverStore.save(server);
		}
	}

	/** Returns whether a tunnel was actually deleted -- only then is the teardown wait needed. */
	private boolean deleteTunnelIgnoringMissing(String domain) {
		try {
			boringProxyClient.deleteTunnel(domain);
			return true;
		} catch (BoringProxyException e) {
			if (!TUNNEL_MISSING_MESSAGE.equals(e.getMessage())) {
				throw e;
			}
			return false;
		}
	}

	private void sleep() {
		try {
			Thread.sleep(TUNNEL_RECREATE_WAIT_MS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while waiting for tunnel teardown", e);
		}
	}

	/** Same shape as LocalWebsiteController's own private toCreateTunnelRequest -- Local Websites always point at the shared selfieproxy-local-websites container through the hidden "This Server" homelab. */
	private CreateTunnelRequestDto toLocalWebsiteTunnelRequest(String domain) {
		return new CreateTunnelRequestDto(
				domain,
				OWNER,
				thisServerAgentProperties.agentName(),
				sitesWebserverProperties.port(),
				sitesWebserverProperties.host(),
				null,
				null,
				null,
				null,
				null,
				"server",
				null,
				null,
				null,
				null,
				null,
				null,
				null);
	}

	/**
	 * Adds the login pages of the export. One with the name, or else the id, of an existing login page replaces
	 * that. Returns the id each has on this server; a server whose login page isn't in it gets the Default one.
	 */
	private Map<String, String> importLoginPages(BackupManifest manifest, Path stagingDir, List<String> failures) {
		Map<String, String> ids = new HashMap<>();
		Path images = stagingDir.resolve(LOGIN_PAGE_IMAGES_PREFIX);
		for (LoginPage page : manifest.loginPagesOrEmpty()) {
			try {
				List<String> errors = new ArrayList<>(page.validate());
				if (LoginPage.DEFAULT_NAME.equalsIgnoreCase(page.name())) {
					errors.add("This name is reserved.");
				}
				if (!errors.isEmpty()) {
					failures.add("Login page " + page.name() + ": " + String.join(" ", errors));
					continue;
				}
				LoginPage existing = loginPageStore.findByName(page.name());
				if (existing == null) {
					existing = loginPageStore.find(page.id());
				}
				String id = existing != null ? existing.id()
						: page.id() != null && page.id().matches("[A-Za-z0-9]{1,64}") ? page.id() : LoginPageStore.newId();
				String light = loginPageImageStore.importFrom(images, page.backgroundLightFilename(), id, "light",
						existing == null ? null : existing.backgroundLightFilename());
				String dark = loginPageImageStore.importFrom(images, page.backgroundDarkFilename(), id, "dark",
						existing == null ? null : existing.backgroundDarkFilename());
				loginPageStore.save(page.withId(id, light, dark));
				ids.put(page.id(), id);
			} catch (Exception e) {
				failures.add("Login page " + page.name() + ": " + e.getMessage());
			}
		}
		return ids;
	}

	/** Those that are part of Selfie Proxy aren't in an export, except in an older one, where they are ignored. */
	private void importLoginLanguages(BackupManifest manifest, List<String> failures) {
		manifest.loginLanguagesOrEmpty().forEach((code, text) -> {
			try {
				if (builtInLanguages.contains(code)) {
					return;
				}
				List<String> errors = !LoginLanguages.isKnown(code) ? List.of("Unknown language.")
						: text == null ? List.of("It has no texts.") : text.validate();
				if (errors.isEmpty()) {
					loginLanguageStore.save(code, text);
				} else {
					failures.add("Language " + LoginLanguages.label(code) + ": " + String.join(" ", errors));
				}
			} catch (Exception e) {
				failures.add("Language " + LoginLanguages.label(code) + ": " + e.getMessage());
			}
		});
	}

	/** Re-zips the staged local-websites/&lt;fqdn&gt;/ directory in memory and feeds it through StaticSiteProvisioner's existing atomic-swap upload path -- local sites are small enough that the extra round trip isn't worth a Path-based overload. */
	/** sourceFqdn is where the content lives in the staged ZIP (local-websites/&lt;sourceFqdn&gt;/); targetFqdn is where it's restored to -- they differ whenever the restore wizard retargeted the site to a different domain than the ZIP's own. */
	private void restoreLocalWebsiteContent(Path stagingDir, String sourceFqdn, String targetFqdn) throws IOException {
		Path siteDir = stagingDir.resolve("local-websites").resolve(sourceFqdn);
		if (!Files.isDirectory(siteDir)) {
			return;
		}
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
			ZipUtils.writeDirectoryEntries(siteDir, "", zip);
		}
		staticSiteProvisioner.replaceContents(targetFqdn, new ByteArrayInputStream(buffer.toByteArray()));
	}

	private BackupManifest readManifest(Path stagingDir) {
		Path manifestFile = stagingDir.resolve(MANIFEST_ENTRY);
		if (!Files.exists(manifestFile)) {
			throw new IllegalArgumentException("Configuration export is missing manifest.json, or the staging id is unknown/expired.");
		}
		BackupManifest manifest;
		try {
			// Read as a tree and migrate first, exactly as ServerStore does on startup: an export
			// taken before the Authentication methods change carries ssoProtected, which this
			// mapper (FAIL_ON_UNKNOWN_PROPERTIES left on) would otherwise reject outright. Doing it
			// here rather than bumping CURRENT_VERSION is deliberate -- a version bump makes the
			// check below *reject* older exports, when the whole point is to keep importing them.
			JsonNode root = objectMapper.readTree(manifestFile.toFile());
			WebAuthMigration.migrateServers(root.get("servers"));
			manifest = objectMapper.treeToValue(root, BackupManifest.class);
		} catch (Exception e) {
			throw new IllegalArgumentException("Failed to read configuration export manifest.json", e);
		}
		if (manifest.version() != BackupManifest.CURRENT_VERSION) {
			throw new IllegalArgumentException(
					"Unsupported configuration export version " + manifest.version() + " (expected " + BackupManifest.CURRENT_VERSION + ")");
		}
		return manifest;
	}

	private void deleteStagingQuietly(Path dir) {
		try {
			ZipUtils.deleteRecursively(dir);
		} catch (IOException e) {
			log.warn("Failed to clean up restore staging directory {}", dir, e);
		}
	}
}
