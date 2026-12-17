package online.selfieproxy.portal.identityprovider.dto;

import java.time.Instant;

/** Mirrors selfieproxy-identity-provider's own UserSummaryDto. sessionEndsAt is null when the user isn't logged in. */
public record UserSummaryDto(String username, boolean isAdmin, boolean disabled, Instant lastLoginAt,
		Instant sessionEndsAt, boolean rememberMe) {
}
