package online.selfieproxy.portal.domain;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class GatewayPortsChecker {

	private static final Logger log = LoggerFactory.getLogger(GatewayPortsChecker.class);
	private static final int MAX_INCLUDE_DEPTH = 8;

	private final Path sshdConfigPath;

	public GatewayPortsChecker(@Value("${selfieproxy.sshd-config-path}") String sshdConfigPath) {
		this.sshdConfigPath = Path.of(sshdConfigPath);
	}

	public boolean isConfigured() {
		String value = gatewayPorts(sshdConfigPath, 0);
		return value != null && (value.equalsIgnoreCase("yes") || value.equalsIgnoreCase("clientspecified"));
	}

	private String gatewayPorts(Path file, int depth) {
		List<String> lines;
		try {
			lines = Files.readAllLines(file);
		} catch (IOException e) {
			log.debug("Could not read {} to check GatewayPorts: {}", file, e.getMessage());
			return null;
		}
		for (String line : lines) {
			String trimmed = line.strip();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				continue;
			}
			String[] parts = trimmed.split("\\s+", 2);
			String keyword = parts[0];
			if (keyword.equalsIgnoreCase("Match")) {
				return null;
			}
			if (parts.length < 2) {
				continue;
			}
			if (keyword.equalsIgnoreCase("GatewayPorts")) {
				return parts[1].strip();
			}
			if (keyword.equalsIgnoreCase("Include") && depth < MAX_INCLUDE_DEPTH) {
				for (String pattern : parts[1].strip().split("\\s+")) {
					for (Path included : expand(pattern)) {
						String value = gatewayPorts(included, depth + 1);
						if (value != null) {
							return value;
						}
					}
				}
			}
		}
		return null;
	}

	private List<Path> expand(String pattern) {
		Path base = sshdConfigPath.getParent() == null ? Path.of(".") : sshdConfigPath.getParent();
		Path full = Path.of(pattern).isAbsolute() ? Path.of(pattern) : base.resolve(pattern);
		Path dir = full.getParent();
		String glob = full.getFileName().toString();
		if (dir == null || !Files.isDirectory(dir)) {
			return List.of();
		}
		List<Path> matches = new ArrayList<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, glob)) {
			stream.forEach(matches::add);
		} catch (IOException | RuntimeException e) {
			log.debug("Could not list {} to check GatewayPorts: {}", full, e.getMessage());
			return List.of();
		}
		matches.sort(null);
		return matches;
	}
}
