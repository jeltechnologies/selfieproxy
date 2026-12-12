package online.selfieproxy.portal.web;

/**
 * A row on the Homelabs list: name, live connection status (see AgentController.isOnline), exposed
 * server count, and -- null when fine -- what's wrong with this homelab's automatic configuration
 * copies (see HomelabCopiesService).
 */
public record AgentListItem(String name, boolean online, int serverCount, String backupProblem) {
}
