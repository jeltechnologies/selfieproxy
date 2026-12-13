package online.selfieproxy.portal.domain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewayPortsCheckerTest {

	@TempDir
	Path dir;

	private GatewayPortsChecker checker(String main) throws Exception {
		Path config = dir.resolve("sshd_config");
		Files.writeString(config, main);
		Files.createDirectories(dir.resolve("sshd_config.d"));
		return new GatewayPortsChecker(config.toString());
	}

	@Test
	void readsMainFile() throws Exception {
		assertTrue(checker("GatewayPorts clientspecified\n").isConfigured());
		assertFalse(checker("GatewayPorts no\n").isConfigured());
		assertFalse(checker("PermitRootLogin no\n").isConfigured());
	}

	@Test
	void followsIncludedDropInFirst() throws Exception {
		GatewayPortsChecker checker = checker("Include /dev/null\nInclude sshd_config.d/*.conf\nGatewayPorts no\n");
		Files.writeString(dir.resolve("sshd_config.d/00-selfieproxy.conf"), "GatewayPorts clientspecified\n");
		assertTrue(checker.isConfigured());
	}

	@Test
	void absoluteIncludeAndFirstMatchWins() throws Exception {
		GatewayPortsChecker checker = checker("Include " + dir.resolve("sshd_config.d") + "/*.conf\n");
		Files.writeString(dir.resolve("sshd_config.d/00-a.conf"), "GatewayPorts no\n");
		Files.writeString(dir.resolve("sshd_config.d/10-b.conf"), "GatewayPorts yes\n");
		assertFalse(checker.isConfigured());
	}

	@Test
	void ignoresMatchBlocks() throws Exception {
		assertFalse(checker("Match User bob\n  GatewayPorts yes\n").isConfigured());
	}
}
