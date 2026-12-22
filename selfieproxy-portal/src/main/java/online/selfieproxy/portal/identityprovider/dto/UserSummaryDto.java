package online.selfieproxy.portal.identityprovider.dto;

import java.time.Instant;
import java.util.Map;

/** Mirrors selfieproxy-identity-provider's own UserSummaryDto. sessionEndsAt is null when the user isn't logged in. The admin has no names, email or attributes. */
public record UserSummaryDto(String username, boolean isAdmin, boolean disabled, Instant lastLoginAt,
		Instant sessionEndsAt, boolean rememberMe, String firstName, String lastName, String email,
		Map<String, Object> attributes) {
}
