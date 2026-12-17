package online.selfieproxy.portal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import online.selfieproxy.portal.identityprovider.dto.UserSummaryDto;

class UsersControllerTest {

	private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");

	private static String session(boolean disabled, Duration left, boolean rememberMe) {
		Instant endsAt = left == null ? null : NOW.plus(left);
		return UsersController.sessionText(new UserSummaryDto("alice", false, disabled, null, endsAt, rememberMe), NOW);
	}

	@Test
	void sessionText() {
		assertEquals("Not logged in", session(false, null, false));
		assertEquals("Not logged in", session(false, Duration.ofSeconds(-1), false));
		assertEquals("Disabled", session(true, Duration.ofMinutes(10), false));
		assertEquals("Active, less than a minute left", session(false, Duration.ofSeconds(30), false));
		assertEquals("Active, 24 min left", session(false, Duration.ofMinutes(24).plusSeconds(30), false));
		assertEquals("Active, 9 h 12 min left", session(false, Duration.ofMinutes(9 * 60 + 12), false));
		assertEquals("Active, 2 h left", session(false, Duration.ofHours(2), false));
		assertEquals("Active, 27 days left (Remember me)", session(false, Duration.ofDays(27).plusHours(3), true));
	}
}
