package online.selfieproxy.portal.boringproxy.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * What a homelab agent last reported about its automatic configuration copies (boringproxy's
 * GET /rest/configuration-copies, see the reverseproxy's config_copies.go) -- kept in memory there
 * and refreshed by every agent at least hourly, so it's empty for up to an hour after the
 * reverseproxy restarts.
 *
 * @param status     ok, key-replaced, no-volume, not-writable or error
 * @param detail     human-readable detail for a problem status, eg. the error, or when the key was replaced
 * @param savedAt    RFC 3339 time of the newest copy the agent has on disk, null if none
 * @param sizeBytes  size of that newest copy
 * @param keyId      id of the agent's current key (see AgentKeyCrypto.keyId)
 * @param reportedAt RFC 3339 time of this report
 */
public record ConfigurationCopyStatusDto(
		@JsonProperty("status") String status,
		@JsonProperty("detail") String detail,
		@JsonProperty("saved_at") String savedAt,
		@JsonProperty("size_bytes") long sizeBytes,
		@JsonProperty("key_id") String keyId,
		@JsonProperty("reported_at") String reportedAt) {
}
