package online.selfieproxy.portal.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import online.selfieproxy.portal.boringproxy.InternalTokenProvider;
import online.selfieproxy.portal.config.BoringProxyProperties;
import online.selfieproxy.portal.config.ThisServerAgentProperties;
import online.selfieproxy.portal.domain.BackupService;
import online.selfieproxy.portal.security.AgentKeyCrypto;

import jakarta.servlet.http.HttpServletResponse;

/**
 * The daily disaster-recovery copy a homelab agent keeps (see selfieproxy-portal/CLAUDE.md's
 * "Automatic copies in homelabs"). Never called by a browser: selfieproxy-reverseproxy's
 * /api/configuration-export authenticates the agent with its own secret, then calls this over
 * localhost with its internal REST token -- the same ephemeral token this portal already reads to
 * call boringproxy (InternalTokenProvider), used here in the opposite direction. That token check
 * is the only gate, since SessionInterceptor skips /internal/** (there's no SSO session on a
 * machine call) and boringproxy also refuses /internal/ on the public portal domain.
 */
@Controller
public class InternalBackupController {

	private static final Logger log = LoggerFactory.getLogger(InternalBackupController.class);

	private final BackupService backupService;
	private final InternalTokenProvider internalTokenProvider;
	private final ThisServerAgentProperties thisServerAgentProperties;
	private final BoringProxyProperties boringProxyProperties;

	public InternalBackupController(BackupService backupService, InternalTokenProvider internalTokenProvider,
			ThisServerAgentProperties thisServerAgentProperties, BoringProxyProperties boringProxyProperties) {
		this.backupService = backupService;
		this.internalTokenProvider = internalTokenProvider;
		this.thisServerAgentProperties = thisServerAgentProperties;
		this.boringProxyProperties = boringProxyProperties;
	}

	@GetMapping("/internal/configuration-export")
	public void export(@RequestHeader(name = "X-Selfieproxy-Internal-Token", required = false) String token,
			@RequestParam(required = false) String recipient, @RequestParam(required = false) String agent,
			@RequestParam(defaultValue = "false") boolean localWebsites,
			HttpServletResponse response) throws IOException {
		if (!validToken(token)) {
			reject(response, HttpServletResponse.SC_UNAUTHORIZED, "Invalid internal token");
			return;
		}
		if (agent == null || agent.isBlank() || thisServerAgentProperties.agentName().equals(agent)) {
			reject(response, HttpServletResponse.SC_FORBIDDEN, "No configuration copies for this homelab");
			return;
		}
		if (!AgentKeyCrypto.isValidRecipient(recipient)) {
			reject(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid agent public key");
			return;
		}
		response.setContentType("application/zip");
		response.setHeader("X-Selfieproxy-Primary-Domain", boringProxyProperties.primaryDomain());
		response.setHeader("X-Selfieproxy-Key-Id", AgentKeyCrypto.keyId(recipient));
		log.info("Building configuration copy for homelab {}", agent);
		backupService.writeAgentBackup(response.getOutputStream(), recipient, localWebsites);
	}

	/** boringproxy writes a fresh token on every start, so a mismatch is re-read once before refusing -- same as BoringProxyClient's 401 retry. */
	private boolean validToken(String token) {
		if (token == null || token.isBlank()) {
			return false;
		}
		if (matches(token, internalTokenProvider.get())) {
			return true;
		}
		internalTokenProvider.invalidate();
		return matches(token, internalTokenProvider.get());
	}

	private static boolean matches(String a, String b) {
		return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
	}

	/** Not sendError: that forwards to /error, which SessionInterceptor answers with its own 403. */
	private static void reject(HttpServletResponse response, int status, String message) throws IOException {
		response.setStatus(status);
		response.setContentType("text/plain;charset=UTF-8");
		response.getWriter().write(message);
	}
}
