package online.selfieproxy.portal.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import online.selfieproxy.portal.boringproxy.BoringProxyClient;
import online.selfieproxy.portal.boringproxy.dto.ConfigurationCopyStatusDto;
import online.selfieproxy.portal.config.ThisServerAgentProperties;

/**
 * The "Automatic copies in homelabs" status on the Export configuration page, and the warning
 * badge on the Homelabs list -- built from what every agent reports to boringproxy about the
 * configuration copy it saves once a day at its -daily-backup-time, for disaster recovery (see
 * selfieproxy-portal/CLAUDE.md).
 */
@Component
public class HomelabCopiesService {

	private static final Logger log = LoggerFactory.getLogger(HomelabCopiesService.class);

	/** A copy older than this no longer counts as recent -- several missed copies, so one hiccup doesn't warn. */
	static final Duration RECENT = Duration.ofHours(48);

	private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'");

	private final BoringProxyClient boringProxyClient;
	private final ThisServerAgentProperties thisServerAgentProperties;

	public HomelabCopiesService(BoringProxyClient boringProxyClient, ThisServerAgentProperties thisServerAgentProperties) {
		this.boringProxyClient = boringProxyClient;
		this.thisServerAgentProperties = thisServerAgentProperties;
	}

	/**
	 * @param problem null when this homelab's copies are fine (or are turned off), otherwise
	 *                what's wrong and how to fix it, in plain words
	 */
	public record HomelabCopy(String homelab, String lastCopy, String size, String problem, boolean reported) {
	}

	/**
	 * @param warning null, or the page-level warning: no homelab has a copy from the last 48 hours
	 * @param notice  null, or a friendlier note when no homelab has reported anything yet (no agent has
	 *                copies turned on, or the reverseproxy restarted less than an hour ago)
	 */
	public record Overview(List<HomelabCopy> homelabs, String warning, String notice) {
	}

	public Overview overview() {
		List<String> names;
		Map<String, ConfigurationCopyStatusDto> reports;
		try {
			names = boringProxyClient.listAgents().keySet().stream()
					.filter(name -> !thisServerAgentProperties.agentName().equals(name))
					.sorted(Comparator.comparing(String::toLowerCase))
					.toList();
			reports = boringProxyClient.listConfigurationCopies();
		} catch (RuntimeException e) {
			log.warn("Could not read configuration copy status from boringproxy: {}", e.getMessage());
			return new Overview(List.of(), null, null);
		}

		Instant now = Instant.now();
		List<HomelabCopy> rows = new ArrayList<>();
		boolean anyReported = false;
		boolean anyCopy = false;
		boolean anyRecent = false;
		for (String name : names) {
			ConfigurationCopyStatusDto report = reports.get(name);
			if (report == null) {
				rows.add(new HomelabCopy(name, null, null, null, false));
				continue;
			}
			anyReported = true;
			Instant savedAt = parse(report.savedAt());
			if (savedAt != null) {
				anyCopy = true;
			}
			boolean recent = savedAt != null && Duration.between(savedAt, now).compareTo(RECENT) <= 0;
			if (recent) {
				anyRecent = true;
			}
			String problem = problem(report, savedAt, recent);
			rows.add(new HomelabCopy(name, savedAt == null ? null : DISPLAY.format(savedAt.atOffset(ZoneOffset.UTC)),
					savedAt == null ? null : formatSize(report.sizeBytes()), problem, true));
		}

		String warning = null;
		String notice = null;
		if (!names.isEmpty() && anyCopy && !anyRecent) {
			warning = "No homelab has a copy of this configuration from the last 48 hours. If this server stops working, "
					+ "you could only restore an older configuration.";
		} else if (!names.isEmpty() && !anyReported) {
			notice = "No homelab saves copies of this configuration yet. To turn them on, run a homelab's agent with the "
					+ "command from How to connect on its Homelabs page. Agents report at least once an hour.";
		}
		return new Overview(rows, warning, notice);
	}

	/** Homelab name to problem text, only for homelabs that have one -- for the Homelabs list's warning badge. */
	public Map<String, String> problemsByHomelab() {
		Map<String, String> problems = new HashMap<>();
		for (HomelabCopy row : overview().homelabs()) {
			if (row.problem() != null) {
				problems.put(row.homelab(), row.problem());
			}
		}
		return problems;
	}

	private static String problem(ConfigurationCopyStatusDto report, Instant savedAt, boolean recent) {
		String detail = report.detail() == null || report.detail().isBlank() ? "" : " " + report.detail();
		String status = report.status() == null ? "" : report.status();
		return switch (status) {
			case "no-volume" -> "No backup folder. Add the selfieproxy-backups volume to this homelab's docker-compose.yaml (see How to connect on its Homelabs page).";
			case "not-writable" -> "The backup folder is not writable by the agent." + detail;
			case "error" -> "Could not save a copy." + detail;
			case "key-replaced" -> "The agent key was replaced." + detail
					+ " Copies made before then need the old key to restore passwords and tokens.";
			default -> savedAt == null || recent ? null : "The newest copy is more than 48 hours old.";
		};
	}

	private static Instant parse(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return OffsetDateTime.parse(value).toInstant();
		} catch (DateTimeParseException e) {
			return null;
		}
	}

	static String formatSize(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return (bytes / 1024) + " KB";
		}
		return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
	}
}
