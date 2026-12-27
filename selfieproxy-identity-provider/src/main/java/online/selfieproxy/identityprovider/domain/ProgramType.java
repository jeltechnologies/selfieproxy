package online.selfieproxy.identityprovider.domain;

/**
 * WEBSITE: users log in, and its server keeps a client secret. BROWSER: users log in, but it runs entirely in the browser,
 * which can't keep a secret. SERVICE: no users, it logs in as itself with its secret, or only receives tokens.
 */
public enum ProgramType {
	WEBSITE, BROWSER, SERVICE;

	public boolean hasSecret() {
		return this != BROWSER;
	}

	public boolean hasUsers() {
		return this != SERVICE;
	}
}
