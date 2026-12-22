package online.selfieproxy.identityprovider.internalapi.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * One row for the portal's Users list/edit pages -- never carries a password hash. lastLoginAt: when the
 * password was last typed. sessionEndsAt: when it has to be typed again unless there's activity first,
 * null when not logged in -- see IdpSessionService.activeLogins.
 * The admin has no names, email, attributes or groups (ids).
 */
public record UserSummaryDto(String username, boolean isAdmin, boolean disabled, Instant lastLoginAt,
		Instant sessionEndsAt, boolean rememberMe, String firstName, String lastName, String email,
		Map<String, Object> attributes, List<String> groups) {
}
