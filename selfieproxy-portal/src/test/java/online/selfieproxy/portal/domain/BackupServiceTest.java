package online.selfieproxy.portal.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.boringproxy.BoringProxyException;
import online.selfieproxy.portal.boringproxy.dto.AgentStatusDto;
import online.selfieproxy.portal.boringproxy.dto.CreateTunnelRequestDto;
import online.selfieproxy.portal.boringproxy.dto.TunnelDto;
import online.selfieproxy.portal.security.NetworkServiceCredentialCipher;
import online.selfieproxy.portal.config.BackupProperties;
import online.selfieproxy.portal.config.BoringProxyProperties;
import online.selfieproxy.portal.identityprovider.IdentityProviderClient;
import online.selfieproxy.portal.identityprovider.dto.LoginLanguageDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramDto;
import online.selfieproxy.portal.identityprovider.dto.ProgramResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserExportDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupDto;
import online.selfieproxy.portal.identityprovider.dto.UserGroupResultDto;
import online.selfieproxy.portal.identityprovider.dto.UserResultDto;
import online.selfieproxy.portal.config.SitesWebserverProperties;
import online.selfieproxy.portal.config.ThisServerAgentProperties;

import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class BackupServiceTest {

	@Mock
	private BoringProxyClient boringProxyClient;
	@Mock
	private ServerStore serverStore;
	@Mock
	private LocalWebsiteStore localWebsiteStore;
	@Mock
	private StaticSiteProvisioner staticSiteProvisioner;
	@Mock
	private IdentityProviderClient identityProviderClient;

	@TempDir
	Path tempDir;

	private final BoringProxyProperties boringProxyProperties =
			new BoringProxyProperties("example.com", "proxylistener", "selfieproxy", "auth", "console");
	private final ThisServerAgentProperties thisServerAgentProperties =
			new ThisServerAgentProperties("selfieproxy-internal-agent", "/dev/null");
	private final SitesWebserverProperties sitesWebserverProperties =
			new SitesWebserverProperties("127.0.0.1", 8090, "/sites-conf", "/sites");

	private NetworkServiceCredentialCipher cipher;
	private DomainStore domainStore;
	private LoginPageStore loginPageStore;
	private LoginLanguageStore loginLanguageStore;

	private BackupService newService() {
		BackupProperties backupProperties = new BackupProperties(tempDir.resolve("staging").toString());
		cipher = new NetworkServiceCredentialCipher(tempDir.resolve("cipher-key").toString());
		domainStore = new DomainStore(tempDir.resolve("domains.json").toString());
		TunnelMapper tunnelMapper = new TunnelMapper(cipher);
		HiddenTunnelFqdnAssigner fqdnAssigner = new HiddenTunnelFqdnAssigner(boringProxyClient);
		TerminalSettingsStore terminalSettingsStore =
				new TerminalSettingsStore(tempDir.resolve("remote-console-settings.json").toString());
		IdentityProviderClient languagesClient = org.mockito.Mockito.mock(IdentityProviderClient.class, org.mockito.Mockito.withSettings().strictness(org.mockito.quality.Strictness.LENIENT));
		when(languagesClient.listLoginLanguages()).thenReturn(List.of(new LoginLanguageDto("English", List.of("en", "en-US"))));
		BuiltInLanguages builtInLanguages = new BuiltInLanguages(languagesClient);
		loginLanguageStore = new LoginLanguageStore(tempDir.resolve("login-languages.json").toString(), builtInLanguages);
		loginPageStore = new LoginPageStore(tempDir.resolve("login-pages.json").toString());
		return new BackupService(boringProxyClient, tunnelMapper, boringProxyProperties, serverStore,
				fqdnAssigner, localWebsiteStore, staticSiteProvisioner, sitesWebserverProperties,
				thisServerAgentProperties, terminalSettingsStore, loginPageStore, loginLanguageStore, builtInLanguages,
				backupProperties, new LoginPageImageStore(tempDir.resolve("login-pages").toString()), identityProviderClient,
				cipher, new DomainService(domainStore, boringProxyProperties), domainStore);
	}

	@Test
	void writeBackupThenStageRestoreRoundTripsManifest() throws IOException {
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		Server server = new Server("blog", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		when(serverStore.values()).thenReturn(List.of(server));
		when(localWebsiteStore.list()).thenReturn(List.of(new LocalWebsite("blogsite", "example.com", null, false)));

		BackupService service = newService();
		ByteArrayOutputStream backupBytes = new ByteArrayOutputStream();
		RestoreSelection selection = new RestoreSelection(List.of("lab1"), List.of("blog.example.com"), List.of("blogsite.example.com"), Map.of());
		service.writeBackup(backupBytes, ZoneOffset.UTC, selection);

		String stagingId = service.stageRestore(new ByteArrayInputStream(backupBytes.toByteArray()));
		BackupManifest manifest = service.readStagedManifest(stagingId);

		assertEquals(List.of("lab1"), manifest.homelabs());
		assertEquals(1, manifest.servers().size());
		assertEquals("blog", manifest.servers().get(0).subdomain());
		assertEquals(1, manifest.localWebsites().size());
		assertEquals("blogsite.example.com", manifest.localWebsites().get(0).fqdn());
	}

	private static LoginLanguageText dutch(String welcome) {
		return new LoginLanguageText(welcome, "Gebruikersnaam", "Wachtwoord", "Onthoud mij", "Inloggen", "Onjuist.", "Uitgeschakeld.",
				"Te veel pogingen.", "Uitgelogd.", "Opnieuw inloggen", "Beschermd door");
	}

	private byte[] zip(Map<String, byte[]> entries) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
				zip.putNextEntry(new ZipEntry(entry.getKey()));
				zip.write(entry.getValue());
				zip.closeEntry();
			}
		}
		return bytes.toByteArray();
	}

	private Server withLoginPage(String subdomain, String loginPageId) {
		return new Server(subdomain, "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.SSO, null, null, null, null, null, null, loginPageId, "Name of " + subdomain, null), null, null, null);
	}

	private Map<String, String> savedLoginPageIds() {
		ArgumentCaptor<Server> saved = ArgumentCaptor.forClass(Server.class);
		verify(serverStore, atLeastOnce()).save(saved.capture());
		Map<String, String> ids = new java.util.HashMap<>();
		saved.getAllValues().forEach(server -> {
			ids.put(server.subdomain(), server.web().loginPageId());
			assertTrue(server.web().loginPageName().startsWith("Name of ") || server.web().loginPageName().equals("Family archive"));
		});
		return ids;
	}

	private void acceptTunnels() {
		when(boringProxyClient.createTunnelCertInBackground(any())).thenAnswer(invocation -> {
			CreateTunnelRequestDto request = invocation.getArgument(0);
			return new TunnelDto(request.domain(), null, 0, null, null, 55555, null, "127.0.0.1",
					request.clientPort(), false, request.tlsTermination(), false, false, "admin", "lab1", null, null, null, null);
		});
	}

	@Test
	void loginPagesAreExportedAndReplaceTheOneWithTheSameName() throws IOException {
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(withLoginPage("a", "id1"), withLoginPage("b", "id2"), withLoginPage("c", "gone")));
		acceptTunnels();
		BackupService service = newService();
		Path images = Files.createDirectories(tempDir.resolve("login-pages"));
		Files.writeString(images.resolve("id1-light.png"), "from the export");
		loginPageStore.save(new LoginPage("id1", "Family", false, true, "id1-light.png", null));
		loginPageStore.save(new LoginPage("id2", "Work", true, false, null, null));
		loginLanguageStore.save("nl", dutch("Welkom bij"));
		RestoreSelection selection = new RestoreSelection(List.of(), List.of("a.example.com", "b.example.com", "c.example.com"), List.of(), Map.of());
		ByteArrayOutputStream exported = new ByteArrayOutputStream();
		service.writeBackup(exported, ZoneOffset.UTC, selection);

		// The other server has its own Family, and no Work.
		loginPageStore.delete("id1");
		loginPageStore.delete("id2");
		loginLanguageStore.save("nl", dutch("Hallo"));
		loginLanguageStore.save("de", dutch("Willkommen bei"));
		Files.delete(images.resolve("id1-light.png"));
		Files.writeString(images.resolve("other-dark.gif"), "replaced");
		loginPageStore.save(new LoginPage("other", "family", true, true, null, "other-dark.gif"));

		RestoreResult result = service.applyRestore(service.stageRestore(new ByteArrayInputStream(exported.toByteArray())), selection);

		assertEquals(List.of(), result.failures());
		assertEquals(List.of(new LoginPage("other", "Family", false, true, "other-light.png", null),
				new LoginPage("id2", "Work", true, false, null, null)), loginPageStore.list());
		assertEquals("from the export", Files.readString(images.resolve("other-light.png")));
		assertFalse(Files.exists(images.resolve("other-dark.gif")));
		assertEquals(Map.of("nl", dutch("Welkom bij"), "de", dutch("Willkommen bei")), loginLanguageStore.list());
		Map<String, String> ids = savedLoginPageIds();
		assertEquals("other", ids.get("a"));
		assertEquals("id2", ids.get("b"));
		assertNull(ids.get("c"));
	}

	@Test
	void anExportFromBeforeLoginPagesStillImports() throws IOException {
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		acceptTunnels();
		byte[] manifest = """
				{"version": 5, "createdAt": "x", "sourcePrimaryDomain": "example.com", "homelabs": [], "localWebsites": [],
				 "loginScreenSettings": {"title": "T", "logoEnabled": true, "slogan": "S"},
				 "servers": [{"subdomain": "a", "domain": "example.com", "homelabName": "lab1", "host": "h",
				   "web": {"protocol": "HTTP", "port": 80, "authMethod": "SSO", "loginPageName": "Family archive"}}]}
				""".getBytes(StandardCharsets.UTF_8);
		BackupService service = newService();
		RestoreResult result = service.applyRestore(service.stageRestore(new ByteArrayInputStream(zip(Map.of("manifest.json", manifest)))),
				new RestoreSelection(List.of(), List.of("a.example.com"), List.of(), Map.of()));
		assertEquals(List.of(), result.failures());
		assertEquals(List.of(), loginPageStore.list());
		assertNull(savedLoginPageIds().get("a"));
	}

	@Test
	void aLoginPageInAnExportCannotPointOutsideItsFolder() throws IOException {
		BackupService service = newService();
		Files.writeString(tempDir.resolve("secret.png"), "secret");
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, "x", "example.com", List.of(), List.of(), List.of(), null,
				List.of(new LoginPage("../../evil", "Evil", true, true, "../../../secret.png", "../manifest.json"),
						new LoginPage("id3", "default", true, true, null, null),
						new LoginPage("id4", "", true, true, null, null)), null, null, null,
				Map.of("tlh", dutch("x"), "en", dutch("Hi")));
		byte[] zip = zip(Map.of("manifest.json", JsonMapper.builder().build().writeValueAsBytes(manifest)));

		RestoreResult result = service.applyRestore(service.stageRestore(new ByteArrayInputStream(zip)),
				new RestoreSelection(List.of(), List.of(), List.of(), Map.of()));

		assertEquals(List.of("Login page default: This name is reserved.", "Login page : Enter a name for the login page.",
				"Language tlh: Unknown language."), result.failures());
		LoginPage page = loginPageStore.list().get(0);
		assertEquals("Evil", page.name());
		assertTrue(page.id().matches("[a-z0-9]+"), page.id());
		assertNull(page.backgroundLightFilename());
		assertNull(page.backgroundDarkFilename());
		assertEquals("secret", Files.readString(tempDir.resolve("secret.png")));
	}

	@Test
	void writeBackupOnlyIncludesSelectedItems() throws IOException {
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null), "lab2", new AgentStatusDto(null)));
		Server blogServer = new Server("blog", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		Server shopServer = new Server("shop", "example.com", "lab2", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8081, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		when(serverStore.values()).thenReturn(List.of(blogServer, shopServer));
		when(localWebsiteStore.list()).thenReturn(List.of(new LocalWebsite("blogsite", "example.com", null, false), new LocalWebsite("shopsite", "example.com", null, false)));

		BackupService service = newService();
		ByteArrayOutputStream backupBytes = new ByteArrayOutputStream();
		RestoreSelection selection = new RestoreSelection(List.of("lab1"), List.of("blog.example.com"), List.of("blogsite.example.com"), Map.of());
		service.writeBackup(backupBytes, ZoneOffset.UTC, selection);

		String stagingId = service.stageRestore(new ByteArrayInputStream(backupBytes.toByteArray()));
		BackupManifest manifest = service.readStagedManifest(stagingId);

		assertEquals(List.of("lab1"), manifest.homelabs());
		assertEquals(1, manifest.servers().size());
		assertEquals("blog", manifest.servers().get(0).subdomain());
		assertEquals(1, manifest.localWebsites().size());
		assertEquals("blogsite.example.com", manifest.localWebsites().get(0).fqdn());
	}

	/**
	 * The new multi-protocol Application shape: one Application with all 4 protocols enabled must
	 * round-trip through export -> stage -> read with its nested per-protocol configs intact, and
	 * buildManifest must strip both credential slots (Terminal/RemoteDesktop) along the way, exactly
	 * like the old single-protocol withoutSecret() did for its one credential slot.
	 */
	@Test
	void writeBackupThenStageRestoreRoundTripsMultiProtocolServer() throws IOException {
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		Server server = new Server("proxmox", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTPS, 443, WebAuthMethod.SSO, null, null, null, null,
						List.of(AuthException.open("/login*.*"),
								new AuthException("/admin/*", WebAuthMethod.BASIC, "u", "cipher-web", null, null, List.of("g"), null, null, null))),
				new TerminalConfig("proxmox-example-com-22.example.com", 22, 51000, "root", "cipher-ssh"),
				new RemoteDesktopConfig("proxmox-example-com-3389.example.com", RemoteDesktopProtocol.RDP, 3389,
						51001, "admin", "cipher-rdp", true),
				List.of(new PortForwardingConfig("proxmox-example-com-1234.example.com", PortForwardingProtocol.TCP, 1234, 8080, null)));
		when(serverStore.values()).thenReturn(List.of(server));
		when(localWebsiteStore.list()).thenReturn(List.of());

		BackupService service = newService();
		ByteArrayOutputStream backupBytes = new ByteArrayOutputStream();
		RestoreSelection selection = new RestoreSelection(List.of("lab1"), List.of("proxmox.example.com"), List.of(), Map.of());
		service.writeBackup(backupBytes, ZoneOffset.UTC, selection);

		String stagingId = service.stageRestore(new ByteArrayInputStream(backupBytes.toByteArray()));
		BackupManifest manifest = service.readStagedManifest(stagingId);

		assertEquals(1, manifest.servers().size());
		Server exported = manifest.servers().get(0);
		assertEquals("proxmox", exported.subdomain());
		assertEquals(Protocol.HTTPS, exported.web().protocol());
		// Unlike a credential, an authentication exception is not host-bound and survives an export
		// intact -- restoring onto a new host has to bring the same exceptions with it, or the
		// restored Server quietly starts gating paths it did not gate before.
		assertEquals(List.of(AuthException.open("/login*.*"),
				new AuthException("/admin/*", WebAuthMethod.BASIC, "u", null, null, null, List.of("g"), null, null, null)),
				exported.web().authExceptionsOrEmpty());
		assertEquals("proxmox-example-com-22.example.com", exported.terminal().fqdn());
		assertEquals(22, exported.terminal().port());
		assertNull(exported.terminal().encryptedSecret(), "an export must never carry a live credential");
		assertEquals(RemoteDesktopProtocol.RDP, exported.remoteDesktop().protocol());
		assertNull(exported.remoteDesktop().encryptedSecret(), "an export must never carry a live credential");
		assertEquals(1234, exported.portForwarding().get(0).publicPort());
		assertEquals(8080, exported.portForwarding().get(0).targetPort());
	}

	@Test
	void stageRestoreRejectsZipSlipEntries() throws IOException {
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of(), List.of(), List.of(), new TerminalSettings(15, "dark", "default"), null, null, null);
		ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write(JsonMapper.builder().build().writeValueAsBytes(manifest));
			zip.closeEntry();
			zip.putNextEntry(new ZipEntry("../evil.txt"));
			zip.write("hi".getBytes());
			zip.closeEntry();
		}

		BackupService service = newService();
		assertThrows(IOException.class,
				() -> service.stageRestore(new ByteArrayInputStream(zipBytes.toByteArray())));

		Path stagingRoot = tempDir.resolve("staging");
		try (var listing = Files.list(stagingRoot)) {
			assertTrue(listing.findAny().isEmpty(), "a rejected upload must leave no staging directory behind");
		}
	}

	@Test
	void applyRestoreCreatesHomelabWithFreshSecretAndRecreatesServerTunnel() throws IOException {
		Server server = new Server("blog", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of("lab1"), List.of(server), List.of(), new TerminalSettings(15, "dark", "default"), null, null, null);
		ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write(JsonMapper.builder().build().writeValueAsBytes(manifest));
			zip.closeEntry();
		}

		when(boringProxyClient.listAgents()).thenReturn(Map.of());
		doThrow(new BoringProxyException(404, "Tunnel doesn't exist")).when(boringProxyClient)
				.deleteTunnel(eq("blog.example.com"));

		BackupService service = newService();
		String stagingId = service.stageRestore(new ByteArrayInputStream(zipBytes.toByteArray()));

		RestoreResult result = service.applyRestore(stagingId,
				new RestoreSelection(List.of("lab1"), List.of("blog.example.com"), List.of(), Map.of()));

		assertEquals(1, result.homelabsRestored());
		assertEquals(1, result.serversRestored());
		assertEquals(0, result.localWebsitesRestored());
		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());

		verify(boringProxyClient, times(1)).createAgent("admin", "lab1");
		verify(boringProxyClient, times(1)).createToken("admin", "lab1");
		verify(boringProxyClient).createTunnelCertInBackground(any());
		verify(serverStore).save(server);
	}

	@Test
	void applyRestoreAcceptsApexServerWithBlankSubdomain() throws IOException {
		Server server = new Server(null, "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of("lab1"), List.of(server), List.of(), new TerminalSettings(15, "dark", "default"), null, null, null);
		ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write(JsonMapper.builder().build().writeValueAsBytes(manifest));
			zip.closeEntry();
		}

		when(boringProxyClient.listAgents()).thenReturn(Map.of());
		doThrow(new BoringProxyException(404, "Tunnel doesn't exist")).when(boringProxyClient)
				.deleteTunnel(eq("example.com"));

		BackupService service = newService();
		String stagingId = service.stageRestore(new ByteArrayInputStream(zipBytes.toByteArray()));

		RestoreResult result = service.applyRestore(stagingId,
				new RestoreSelection(List.of("lab1"), List.of("example.com"), List.of(), Map.of()));

		assertEquals(1, result.serversRestored());
		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());
		verify(serverStore).save(server);
	}

	/**
	 * A multi-protocol Application must create exactly one tunnel per enabled protocol on restore
	 * (not one, not four regardless of what's actually enabled), and the saved record must carry
	 * back each remote-access protocol's boringproxy-assigned exposedPort captured from that
	 * specific createTunnel response.
	 */
	@Test
	void applyRestoreCreatesOneTunnelPerEnabledProtocol() throws IOException {
		Server server = new Server("proxmox", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTPS, 443, WebAuthMethod.NONE, null, null, null, null, null),
				new TerminalConfig("proxmox-example-com-22.example.com", 22, null, "root", null),
				null,
				List.of(new PortForwardingConfig("proxmox-example-com-1234.example.com", PortForwardingProtocol.TCP, 1234, 8080, null)));
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of(), List.of(server), List.of(), new TerminalSettings(15, "dark", "default"), null, null, null);
		ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write(JsonMapper.builder().build().writeValueAsBytes(manifest));
			zip.closeEntry();
		}

		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(boringProxyClient.createTunnelCertInBackground(any())).thenAnswer(invocation -> {
			CreateTunnelRequestDto request = invocation.getArgument(0);
			return new TunnelDto(request.domain(), null, 0, null, null, 55555, null, "127.0.0.1",
					request.clientPort(), Boolean.TRUE.equals(request.allowExternalTcp()), request.tlsTermination(),
					false, false, "admin", "lab1", null, null, null, null);
		});

		BackupService service = newService();
		String stagingId = service.stageRestore(new ByteArrayInputStream(zipBytes.toByteArray()));

		RestoreResult result = service.applyRestore(stagingId,
				new RestoreSelection(List.of(), List.of("proxmox.example.com"), List.of(), Map.of()));

		assertEquals(1, result.serversRestored());
		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());
		verify(boringProxyClient, times(3)).createTunnelCertInBackground(any());

		ArgumentCaptor<Server> savedCaptor = ArgumentCaptor.forClass(Server.class);
		verify(serverStore, atLeastOnce()).save(savedCaptor.capture());
		Server saved = savedCaptor.getValue();
		assertEquals(55555, saved.terminal().exposedPort());
		assertNull(saved.remoteDesktop());
		assertEquals(1234, saved.portForwarding().get(0).publicPort());
	}

	@Test
	void applyRestoreSkipsContentRestoreForRedirectModeLocalWebsite() throws IOException {
		LocalWebsite site = new LocalWebsite("old", "example.com", "https://www.example.com", false);
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of(), List.of(), List.of(site), new TerminalSettings(15, "dark", "default"), null, null, null);
		ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write(JsonMapper.builder().build().writeValueAsBytes(manifest));
			zip.closeEntry();
		}

		doThrow(new BoringProxyException(404, "Tunnel doesn't exist")).when(boringProxyClient)
				.deleteTunnel(eq("old.example.com"));

		BackupService service = newService();
		String stagingId = service.stageRestore(new ByteArrayInputStream(zipBytes.toByteArray()));

		RestoreResult result = service.applyRestore(stagingId,
				new RestoreSelection(List.of(), List.of(), List.of("old.example.com"), Map.of()));

		assertEquals(1, result.localWebsitesRestored());
		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());
		verify(staticSiteProvisioner).provision("old.example.com", "https://www.example.com");
		verify(staticSiteProvisioner, never()).replaceContents(any(), any());
		verify(localWebsiteStore).save(site);
	}

	@Test
	void diffManifestFlagsExistingItemsAgainstLiveState() {
		Server existingServer = new Server("blog", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		Server newServer = new Server("shop", "example.com", "lab2", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8081, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of("lab1", "lab2"), List.of(existingServer, newServer),
				List.of(new LocalWebsite("blogsite", "example.com", null, false), new LocalWebsite("newsite", "example.com", null, false)),
				new TerminalSettings(15, "dark", "default"), null, null, null);

		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.find("blog.example.com")).thenReturn(existingServer);
		when(serverStore.find("shop.example.com")).thenReturn(null);
		when(localWebsiteStore.find("blogsite.example.com")).thenReturn(new LocalWebsite("blogsite", "example.com", null, false));
		when(localWebsiteStore.find("newsite.example.com")).thenReturn(null);

		BackupService service = newService();
		RestoreDiff diff = service.diffManifest(manifest);

		assertEquals(Set.of("lab1"), diff.existingHomelabs());
		assertEquals(Set.of("blog.example.com"), diff.existingServerFqdns());
		assertEquals(Set.of("blogsite.example.com"), diff.existingLocalWebsiteFqdns());
	}

	// Test-only age key pairs (generated with filippo.io/age, the library the agent itself uses).
	private static final String AGENT_KEY_FILE = "# created: 2026-12-12T00:00:00Z\n"
			+ "# public key: age1swukkug4jqu4ptclw2a0qh4aw89j7srcqlyfspldf3m3l9tep4xszfsnh6\n"
			+ "AGE-SECRET-KEY-1QPEJ96NLCMLRJADDJ6SP2GSZ8LHSSU76KK9RCR38CXNSGXLRU9ZQCM8JD9\n";
	private static final String AGENT_RECIPIENT = "age1swukkug4jqu4ptclw2a0qh4aw89j7srcqlyfspldf3m3l9tep4xszfsnh6";
	private static final String OTHER_AGENT_KEY = "AGE-SECRET-KEY-1JWTGWZ2VLT07EQMFSMAZJ887QFL24WN9JF2WUV28FEYSCGD6VA8SEAMRJ7";

	private Server protectedServer(NetworkServiceCredentialCipher cipher) {
		return new Server("nas", "example.com", "lab1", "192.168.1.10",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.BASIC, "alice", cipher.encrypt("web-pass"), null, null,
						List.of(new AuthException("/api/*", WebAuthMethod.TOKEN, null, null, "X-Key", cipher.encrypt("api-token"), null, null, null, null))),
				new TerminalConfig("nas-terminal.example.com", 22, 51000, "root", cipher.encrypt("ssh-pass")),
				new RemoteDesktopConfig("nas-remotedesktop.example.com", RemoteDesktopProtocol.RDP, 3389, 51001, "admin",
						cipher.encrypt("rdp-pass"), true),
				null);
	}

	private byte[] agentBackup(BackupService service) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		service.writeAgentBackup(out, AGENT_RECIPIENT);
		return out.toByteArray();
	}

	@Test
	void agentBackupCarriesCredentialsOnlyTheAgentKeyCanRestore() throws Exception {
		BackupService service = newService();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(protectedServer(cipher)));
		when(localWebsiteStore.list()).thenReturn(List.of());

		byte[] zip = agentBackup(service);
		String manifestJson = new String(zip, java.nio.charset.StandardCharsets.ISO_8859_1);
		assertTrue(!manifestJson.contains("api-token"), "credentials must never be in the ZIP in plain text");
		assertTrue(!manifestJson.contains("web-pass"), "credentials must never be in the ZIP in plain text");

		// The import runs on a different server, with its own cipher key.
		Path otherServer = tempDir.resolve("other-server");
		Files.createDirectories(otherServer);
		tempDir = otherServer;
		BackupService target = newService();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));

		String stagingId = target.stageRestore(new ByteArrayInputStream(zip), AGENT_KEY_FILE);
		Server staged = target.readStagedManifest(stagingId).servers().get(0);
		assertTrue(BackupService.isStagedCredential(staged.web().basicPassword()));
		assertTrue(BackupService.isStagedCredential(staged.terminal().encryptedSecret()));

		when(boringProxyClient.createTunnelCertInBackground(any())).thenAnswer(invocation -> {
			CreateTunnelRequestDto request = invocation.getArgument(0);
			return new TunnelDto(request.domain(), null, 0, null, null, 55555, null, "127.0.0.1",
					request.clientPort(), false, request.tlsTermination(), false, false, "admin", "lab1", null, null, null, null);
		});
		RestoreResult result = target.applyRestore(stagingId,
				new RestoreSelection(List.of(), List.of("nas.example.com"), List.of(), Map.of()));
		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());

		ArgumentCaptor<Server> saved = ArgumentCaptor.forClass(Server.class);
		verify(serverStore, atLeastOnce()).save(saved.capture());
		assertEquals("web-pass", cipher.decrypt(saved.getValue().web().basicPassword()));
		assertEquals("api-token", cipher.decrypt(saved.getValue().web().authExceptions().get(0).tokenValue()));
		assertEquals("ssh-pass", cipher.decrypt(saved.getValue().terminal().encryptedSecret()));
		assertEquals("rdp-pass", cipher.decrypt(saved.getValue().remoteDesktop().encryptedSecret()));
	}

	@Test
	void agentBackupCarriesCertificatesAndRestoreImportsOnlyThoseOfRestoredTunnels() throws Exception {
		String issuer = "certificates/acme-v02.api.letsencrypt.org-directory/";
		Map<String, String> certificates = Map.of(
				issuer + "nas.example.com/nas.example.com.key", "c2VjcmV0LWtleQ==",
				issuer + "nas.example.com/nas.example.com.crt", "Y2VydA==",
				issuer + "other.example.com/other.example.com.key", "b3RoZXI=");
		BackupService service = newService();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(protectedServer(cipher)));
		when(localWebsiteStore.list()).thenReturn(List.of());
		when(boringProxyClient.exportCertificates()).thenReturn(certificates);

		byte[] zip = agentBackup(service);
		String raw = new String(zip, java.nio.charset.StandardCharsets.ISO_8859_1);
		assertTrue(raw.contains("certificates.age"), "copy must carry the certificates");
		assertTrue(!raw.contains("c2VjcmV0LWtleQ"), "private keys must never be in the ZIP in plain text");

		Path otherServer = tempDir.resolve("other-server");
		Files.createDirectories(otherServer);
		tempDir = otherServer;
		BackupService target = newService();
		when(boringProxyClient.createTunnelCertInBackground(any())).thenAnswer(invocation -> {
			CreateTunnelRequestDto request = invocation.getArgument(0);
			return new TunnelDto(request.domain(), null, 0, null, null, 55555, null, "127.0.0.1",
					request.clientPort(), false, request.tlsTermination(), false, false, "admin", "lab1", null, null, null, null);
		});

		String stagingId = target.stageRestore(new ByteArrayInputStream(zip), AGENT_KEY_FILE);
		RestoreResult result = target.applyRestore(stagingId,
				new RestoreSelection(List.of(), List.of("nas.example.com"), List.of(), Map.of()));
		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());

		@SuppressWarnings("unchecked")
		ArgumentCaptor<Map<String, String>> imported = ArgumentCaptor.forClass(Map.class);
		org.mockito.InOrder order = org.mockito.Mockito.inOrder(boringProxyClient);
		order.verify(boringProxyClient).importCertificates(imported.capture());
		order.verify(boringProxyClient, atLeastOnce()).createTunnelCertInBackground(any());
		assertEquals(Map.of(issuer + "nas.example.com/nas.example.com.key", "c2VjcmV0LWtleQ==",
				issuer + "nas.example.com/nas.example.com.crt", "Y2VydA=="), imported.getValue());
	}

	@Test
	void restoreWithoutAgentKeyImportsNoCertificates() throws Exception {
		BackupService service = newService();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(protectedServer(cipher)));
		when(localWebsiteStore.list()).thenReturn(List.of());
		when(boringProxyClient.exportCertificates()).thenReturn(Map.of(
				"certificates/acme-v02.api.letsencrypt.org-directory/nas.example.com/nas.example.com.key", "a2V5"));
		byte[] zip = agentBackup(service);

		String stagingId = service.stageRestore(new ByteArrayInputStream(zip));
		service.applyRestore(stagingId, new RestoreSelection(List.of(), List.of("nas.example.com"), List.of(), Map.of()));
		verify(boringProxyClient, org.mockito.Mockito.never()).importCertificates(any());
	}

	@Test
	void stageRestoreRefusesAKeyThatDoesNotBelongToTheZip() throws Exception {
		BackupService service = newService();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(protectedServer(cipher)));
		when(localWebsiteStore.list()).thenReturn(List.of());
		byte[] zip = agentBackup(service);

		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> service.stageRestore(new ByteArrayInputStream(zip), OTHER_AGENT_KEY));
		assertEquals("This agent key does not belong to this ZIP.", e.getMessage());
		assertThrows(IllegalArgumentException.class,
				() -> service.stageRestore(new ByteArrayInputStream(zip), "not a key"));
	}

	@Test
	void stageRestoreRefusesAWrongKeyEvenWithoutStoredCredentials() throws Exception {
		BackupService service = newService();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of());
		when(localWebsiteStore.list()).thenReturn(List.of());
		byte[] zip = agentBackup(service);

		assertThrows(IllegalArgumentException.class,
				() -> service.stageRestore(new ByteArrayInputStream(zip), OTHER_AGENT_KEY));
		service.stageRestore(new ByteArrayInputStream(zip), AGENT_KEY_FILE);
	}

	@Test
	void stageRestoreWithoutKeyDropsCredentials() throws Exception {
		BackupService service = newService();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(protectedServer(cipher)));
		when(localWebsiteStore.list()).thenReturn(List.of());
		byte[] zip = agentBackup(service);

		String stagingId = service.stageRestore(new ByteArrayInputStream(zip));
		Server staged = service.readStagedManifest(stagingId).servers().get(0);
		assertFalse(BackupService.isStagedCredential(staged.web().basicPassword()));
		assertFalse(BackupService.isStagedCredential(staged.terminal().encryptedSecret()));
		assertEquals("alice", staged.web().basicUsername());

		when(boringProxyClient.createTunnelCertInBackground(any())).thenAnswer(invocation -> {
			CreateTunnelRequestDto request = invocation.getArgument(0);
			return new TunnelDto(request.domain(), null, 0, null, null, 55555, null, "127.0.0.1",
					request.clientPort(), false, request.tlsTermination(), false, false, "admin", "lab1", null, null, null, null);
		});
		service.applyRestore(stagingId, new RestoreSelection(List.of(), List.of("nas.example.com"), List.of(), Map.of()));
		ArgumentCaptor<Server> saved = ArgumentCaptor.forClass(Server.class);
		verify(serverStore, atLeastOnce()).save(saved.capture());
		assertNull(saved.getValue().web().basicPassword());
		assertNull(saved.getValue().terminal().encryptedSecret());
		assertNull(saved.getValue().remoteDesktop().encryptedSecret());
	}

	@Test
	void applyRestoreAddsMissingDomainsAndImportsUsers() throws IOException {
		Server server = new Server("blog", "second.org", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		String hash = "$2a$10$abcdefghijklmnopqrstuuJ8VJ2y6Yk0QeN3m4yVwTnq8p8Gqk9qS";
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of(), List.of(server), List.of(), new TerminalSettings(15, "dark", "default"),
				null, List.of(new BackupUser("bob", hash, true)), null);
		ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write(JsonMapper.builder().build().writeValueAsBytes(manifest));
			zip.closeEntry();
		}
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(identityProviderClient.importUser(any())).thenReturn(new UserResultDto(true, List.of()));

		BackupService service = newService();
		String stagingId = service.stageRestore(new ByteArrayInputStream(zipBytes.toByteArray()));
		RestoreSelection selection = new RestoreSelection(List.of(), List.of("blog.second.org"), List.of(), Map.of(), List.of("bob"));
		assertEquals(List.of("second.org"), service.domainsToAdd(service.readStagedManifest(stagingId), selection));

		RestoreResult result = service.applyRestore(stagingId, selection);

		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());
		assertEquals(List.of("second.org"), result.domainsAdded());
		assertEquals(1, result.usersRestored());
		assertEquals("second.org", domainStore.find("second.org").name());
		verify(identityProviderClient).importUser(new UserExportDto("bob", hash, true));
	}

	@Test
	void keycloakUsersWhoHaveNotLoggedInYetKeepTheirKeycloakHashThroughBackupAndRestore() throws IOException {
		String bcrypt = "$2a$10$abcdefghijklmnopqrstuuJ8VJ2y6Yk0QeN3m4yVwTnq8p8Gqk9qS";
		String legacy = "argon2id$v=1.3$m=7168$t=5$p=1$c2FsdA==$aGFzaA==";
		when(boringProxyClient.listAgents()).thenReturn(Map.of());
		when(serverStore.values()).thenReturn(List.of());
		when(localWebsiteStore.list()).thenReturn(List.of());
		when(identityProviderClient.exportUsers()).thenReturn(List.of(
				new UserExportDto("arjen", null, false, legacy),
				new UserExportDto("bob", bcrypt, true, null, "Bob", "Smit", "bob@example.com", Map.of("nr", 5, "code", "007"))));
		when(identityProviderClient.importUser(any())).thenReturn(new UserResultDto(true, List.of()));

		BackupService service = newService();
		RestoreSelection selection = new RestoreSelection(List.of(), List.of(), List.of(), Map.of(), List.of("arjen", "bob"));
		ByteArrayOutputStream backupBytes = new ByteArrayOutputStream();
		service.writeBackup(backupBytes, ZoneOffset.UTC, selection);
		String stagingId = service.stageRestore(new ByteArrayInputStream(backupBytes.toByteArray()));
		assertEquals(List.of(new BackupUser("arjen", null, false, legacy), new BackupUser("bob", bcrypt, true, null, "Bob", "Smit", "bob@example.com",
				Map.of("nr", 5, "code", "007"))),
				service.readStagedManifest(stagingId).users());

		RestoreResult result = service.applyRestore(stagingId, selection);

		assertEquals(2, result.usersRestored(), "failures: " + result.failures());
		verify(identityProviderClient).importUser(new UserExportDto("arjen", null, false, legacy));
		verify(identityProviderClient).importUser(new UserExportDto("bob", bcrypt, true, null, "Bob", "Smit",
				"bob@example.com", Map.of("nr", 5, "code", "007")));
	}

	@Test
	void userGroupsAreImportedWithTheUsersAndServersThatUseThem() throws IOException {
		String hash = "$2a$10$abcdefghijklmnopqrstuuJ8VJ2y6Yk0QeN3m4yVwTnq8p8Gqk9qS";
		Server server = new Server("blog", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.SSO, null, null, null, null,
						List.of(new AuthException("/x", WebAuthMethod.SSO, null, null, null, null, List.of("only-here", "family"), null, null, null)),
						List.of("family", "work", "bad"), null, null, null), null, null, null);
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(server));
		when(localWebsiteStore.list()).thenReturn(List.of());
		when(identityProviderClient.exportUsers()).thenReturn(List.of(
				new UserExportDto("bob", hash, false, null, null, null, null, Map.of(), List.of("family"))));
		when(identityProviderClient.listUserGroups()).thenReturn(List.of(new UserGroupDto("family", "Family", 1),
				new UserGroupDto("work", "Work", 0), new UserGroupDto("bad", "Bad", 0), new UserGroupDto("only-here", "Only here", 0), new UserGroupDto("unused", "Unused", 0)));
		when(identityProviderClient.importUser(any())).thenReturn(new UserResultDto(true, List.of()));
		// This server already has a Family group of its own.
		when(identityProviderClient.importUserGroup("family", "Family")).thenReturn(new UserGroupResultDto("other-id", null));
		when(identityProviderClient.importUserGroup("work", "Work")).thenReturn(new UserGroupResultDto("work", null));
		when(identityProviderClient.importUserGroup("only-here", "Only here")).thenReturn(new UserGroupResultDto("new-id", null));
		when(identityProviderClient.importUserGroup("bad", "Bad")).thenReturn(new UserGroupResultDto(null, "No."));

		BackupService service = newService();
		RestoreSelection selection = new RestoreSelection(List.of(), List.of("blog.example.com"), List.of(), Map.of(), List.of("bob"));
		ByteArrayOutputStream backupBytes = new ByteArrayOutputStream();
		service.writeBackup(backupBytes, ZoneOffset.UTC, selection);
		RestoreResult result = service.applyRestore(service.stageRestore(new ByteArrayInputStream(backupBytes.toByteArray())), selection);

		assertEquals(List.of("User group Bad: No."), result.failures());
		verify(identityProviderClient).importUser(new UserExportDto("bob", hash, false, null, null, null, null, Map.of(), List.of("other-id")));
		verify(identityProviderClient, never()).importUserGroup("unused", "Unused");
		verify(boringProxyClient).endSsoSessions("bob");
		ArgumentCaptor<Server> saved = ArgumentCaptor.forClass(Server.class);
		verify(serverStore, atLeastOnce()).save(saved.capture());
		assertEquals(List.of("other-id", "work"), saved.getValue().web().groups());
		assertEquals(List.of("new-id", "other-id"), saved.getValue().web().authExceptions().get(0).groups());
	}

	@Test
	void replaceAllRemovesCurrentConfigurationAndKeepsHomelabsInTheZip() throws IOException {
		Server incoming = new Server("blog", "example.com", "lab1", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		Server current = new Server("old", "example.com", "lab2", "127.0.0.1",
				new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.NONE, null, null, null, null, null), null, null, null);
		BackupManifest manifest = new BackupManifest(BackupManifest.CURRENT_VERSION, Instant.now().toString(),
				"example.com", List.of("lab1"), List.of(incoming), List.of(), new TerminalSettings(15, "dark", "default"),
				null, List.of(), null, List.of(new BackupUserGroup("unused", "Unused")), null);
		ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write(JsonMapper.builder().build().writeValueAsBytes(manifest));
			zip.closeEntry();
		}
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null), "lab2", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(List.of(current));
		when(localWebsiteStore.list()).thenReturn(List.of());
		when(identityProviderClient.listUsers()).thenReturn(List.of(
				new online.selfieproxy.portal.identityprovider.dto.UserSummaryDto("admin", true, false, null, null, false, null, null, null, null, null),
				new online.selfieproxy.portal.identityprovider.dto.UserSummaryDto("carol", false, false, null, null, false, null, null, null, null, null)));
		when(identityProviderClient.listUserGroups()).thenReturn(List.of(new UserGroupDto("old-group", "Old", 0)));
		when(identityProviderClient.importUserGroup("unused", "Unused")).thenReturn(new UserGroupResultDto("unused", null));
		when(boringProxyClient.createTunnelCertInBackground(any())).thenAnswer(invocation -> {
			CreateTunnelRequestDto request = invocation.getArgument(0);
			return new TunnelDto(request.domain(), null, 0, null, null, 55555, null, "127.0.0.1",
					request.clientPort(), false, request.tlsTermination(), false, false, "admin", "lab1", null, null, null, null);
		});

		BackupService service = newService();
		domainStore.save(new SecondaryDomain("old.org"));
		loginPageStore.save(new LoginPage("id1", "Old", true, true, null, null));
		loginLanguageStore.save("nl", dutch("Welkom bij"));
		String stagingId = service.stageRestore(new ByteArrayInputStream(zipBytes.toByteArray()));
		RestoreResult result = service.replaceAll(stagingId);

		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());
		assertEquals(1, result.serversRestored());
		verify(serverStore).delete("old.example.com");
		assertEquals(List.of(), loginPageStore.list());
		assertEquals(Map.of(), loginLanguageStore.list());
		verify(identityProviderClient).deleteUser("carol");
		verify(identityProviderClient, never()).deleteUser("admin");
		verify(identityProviderClient).deleteUserGroup("old-group");
		verify(identityProviderClient).importUserGroup("unused", "Unused");
		verify(boringProxyClient).deleteAgent(any(), eq("lab2"));
		verify(boringProxyClient, never()).deleteAgent(any(), eq("lab1"));
		assertNull(domainStore.find("old.org"));
	}

	@Test
	void agentBackupLeavesOutLocalWebsiteFilesUnlessAskedAndImportKeepsExistingContent() throws Exception {
		BackupService service = newService();
		LocalWebsite site = new LocalWebsite("www", "example.com", null, false);
		when(boringProxyClient.listAgents()).thenReturn(Map.of());
		when(serverStore.values()).thenReturn(List.of());
		when(localWebsiteStore.list()).thenReturn(List.of(site));

		ByteArrayOutputStream small = new ByteArrayOutputStream();
		service.writeAgentBackup(small, AGENT_RECIPIENT);
		verify(staticSiteProvisioner, never()).writeEntries(any(), any(), any());
		ByteArrayOutputStream full = new ByteArrayOutputStream();
		service.writeAgentBackup(full, AGENT_RECIPIENT, true);
		verify(staticSiteProvisioner).writeEntries(eq("www.example.com"), any(), any());

		String stagingId = service.stageRestore(new ByteArrayInputStream(small.toByteArray()));
		RestoreResult result = service.applyRestore(stagingId,
				new RestoreSelection(List.of(), List.of(), List.of("www.example.com"), Map.of()));
		assertTrue(result.failures().isEmpty(), "unexpected failures: " + result.failures());
		assertEquals(1, result.localWebsitesRestored());
		verify(staticSiteProvisioner).provision("www.example.com", null);
		verify(staticSiteProvisioner, never()).replaceContents(any(), any());
	}

	private static final String PROGRAM_HASH = "$2a$10$abcdefghijklmnopqrstuuJ8VJ2y6Yk0QeN3m4yVwTnq8p8Gqk9qS";

	private ProgramDto program(String id, String clientId, String encryptedSecret, List<String> groups) {
		return new ProgramDto(id, clientId, "WEBSITE", false, null, PROGRAM_HASH, encryptedSecret,
				List.of("https://" + clientId + ".example.com/cb"), List.of(), groups, null, clientId + " name");
	}

	/** Restores a copy of a server with two programs, and returns what was imported. */
	private List<ProgramDto> importedPrograms(boolean automaticCopy, String agentKey) throws IOException {
		when(boringProxyClient.listAgents()).thenReturn(Map.of());
		when(serverStore.values()).thenReturn(List.of());
		when(localWebsiteStore.list()).thenReturn(List.of());
		BackupService service = newService();
		List<ProgramDto> exported = List.of(program("p1", "photos", cipher.encrypt("the-client-secret"), List.of("family")),
				program("p2", "worker", null, List.of()));
		when(identityProviderClient.listPrograms()).thenReturn(exported);
		when(identityProviderClient.listUserGroups()).thenReturn(List.of(new UserGroupDto("family", "Family", 0), new UserGroupDto("unused", "Unused", 0)));
		when(identityProviderClient.importUserGroup("family", "Family")).thenReturn(new UserGroupResultDto("other-group", null));
		when(identityProviderClient.importProgram(any())).thenReturn(new ProgramResultDto("x", null), new ProgramResultDto(null, "No."));
		RestoreSelection nothing = new RestoreSelection(List.of(), List.of(), List.of(), Map.of(), List.of());
		ByteArrayOutputStream zip = new ByteArrayOutputStream();
		if (automaticCopy) {
			service.writeAgentBackup(zip, AGENT_RECIPIENT);
		} else {
			service.writeBackup(zip, ZoneOffset.UTC, nothing);
		}
		assertFalse(zip.toString(java.nio.charset.StandardCharsets.ISO_8859_1).contains("the-client-secret"));
		RestoreResult result = service.applyRestore(service.stageRestore(new ByteArrayInputStream(zip.toByteArray()), agentKey), nothing);
		assertEquals(List.of("OIDC client worker: No."), result.failures());
		ArgumentCaptor<ProgramDto> imported = ArgumentCaptor.forClass(ProgramDto.class);
		verify(identityProviderClient, times(2)).importProgram(imported.capture());
		verify(identityProviderClient, never()).importUserGroup("unused", "Unused");
		return imported.getAllValues();
	}

	@Test
	void anAutomaticCopyRestoresProgramsWithTheSecretToShow() throws IOException {
		ProgramDto photos = importedPrograms(true, AGENT_KEY_FILE).getFirst();
		assertEquals("the-client-secret", cipher.decrypt(photos.encryptedSecret()));
		assertEquals(program("p1", "photos", photos.encryptedSecret(), List.of("other-group")), photos);
	}

	@Test
	void withoutTheAgentKeyProgramsStillKeepTheirSecret() throws IOException {
		assertEquals(program("p1", "photos", null, List.of("other-group")), importedPrograms(true, null).getFirst());
	}

	@Test
	void aManualExportRestoresProgramsWithoutTheSecretToShow() throws IOException {
		assertEquals(program("p1", "photos", null, List.of("other-group")), importedPrograms(false, null).getFirst());
	}

	/** One whose client couldn't be imported must never become an open server. */
	@Test
	void serversKeepTheirOidcClientOrGetTheSelfieProxyLogin() throws IOException {
		List<Server> servers = java.util.stream.Stream.of("p1", "p2", "not-in-the-export")
				.map(client -> new Server(client, "example.com", "lab1", "127.0.0.1",
						new WebConfig(Protocol.HTTP, 8080, WebAuthMethod.SSO, null, null, null, null, null, null, null, null, client), null, null, null))
				.toList();
		when(boringProxyClient.listAgents()).thenReturn(Map.of("lab1", new AgentStatusDto(null)));
		when(serverStore.values()).thenReturn(servers);
		when(localWebsiteStore.list()).thenReturn(List.of());
		when(identityProviderClient.listPrograms()).thenReturn(List.of(program("p1", "photos", null, List.of()), program("p2", "worker", null, List.of())));
		when(identityProviderClient.importProgram(any())).thenReturn(new ProgramResultDto("here", null), new ProgramResultDto(null, "No."));
		RestoreSelection all = new RestoreSelection(List.of(), servers.stream().map(Server::fqdn).toList(), List.of(), Map.of(), List.of());
		BackupService service = newService();
		ByteArrayOutputStream zip = new ByteArrayOutputStream();
		service.writeBackup(zip, ZoneOffset.UTC, all);
		service.applyRestore(service.stageRestore(new ByteArrayInputStream(zip.toByteArray())), all);

		ArgumentCaptor<Server> saved = ArgumentCaptor.forClass(Server.class);
		verify(serverStore, times(3)).save(saved.capture());
		for (Server server : saved.getAllValues()) {
			assertEquals(WebAuthMethod.SSO, server.web().authMethod());
			assertEquals(server.subdomain().equals("p1") ? "here" : null, server.web().oidcClientId());
		}
	}
}
