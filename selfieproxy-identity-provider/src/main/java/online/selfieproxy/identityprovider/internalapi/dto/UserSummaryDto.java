package online.selfieproxy.identityprovider.internalapi.dto;

import java.time.Instant;

/**
 * One row for the portal's Users list/edit pages -- never carries a password hash. lastLoginAt: when the
 * password was last typed. sessionEndsAt: when it has to be typed again unless there's activity first,
 * null when not logged in -- see IdpSessionService.activeLogins.
 */
public record UserSummaryDto(String username, boolean isAdmin, boolean disabled, Instant lastLoginAt,
		Instant sessionEndsAt, boolean rememberMe) {
}
