package online.selfieproxy.identityprovider.domain;

import java.time.Instant;

/**
 * A non-admin login: can authenticate against any exposed server protected with single sign on, never the portal -- see UserStore.
 * disabled: may not log in, and every login it had was ended when it was set. Absent in records written before it
 * existed, which binds to false. lastLoginAt: the last time the password was typed, null if never.
 */
public record User(String username, String passwordHash, boolean disabled, Instant lastLoginAt) {

	public User(String username, String passwordHash) {
		this(username, passwordHash, false, null);
	}
}
