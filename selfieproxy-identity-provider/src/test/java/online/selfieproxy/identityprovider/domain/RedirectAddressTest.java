package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RedirectAddressTest {

	private static boolean matches(String entered, String requested) {
		return RedirectAddress.parse(entered).matches(requested);
	}

	@ParameterizedTest
	@CsvSource({
			"*.nordicsdemo.com, https://*.nordicsdemo.com/*",
			"https://*.nordicsdemo.com, https://*.nordicsdemo.com/*",
			"nordicsdemo.com, https://nordicsdemo.com/*",
			"https://Shop.nordicsdemo.com/Callback, https://shop.nordicsdemo.com/Callback",
			"https://shop.nordicsdemo.com, https://shop.nordicsdemo.com/",
			"https://shop.nordicsdemo.com:443/a, https://shop.nordicsdemo.com/a",
			"http://localhost:3000/cb, http://localhost:3000/cb" })
	void anAddressIsStoredCompletely(String entered, String stored) {
		assertEquals(stored, RedirectAddress.parse(entered).toString());
		assertEquals(stored, RedirectAddress.parse(stored).toString());
	}

	@ParameterizedTest
	@ValueSource(strings = { "*", "*.com", "https://*", "https://a.*.com/", "https://a*.example.com/", "https://example.com/*/cb",
			"https://example.com/cb*", "http://example.com/cb", "ftp://example.com/", "javascript:alert(1)", "https://user@example.com/",
			"https://example.com/a/../b", "https://example.com/#x", "https://example.com:99999/", "https://example.com/a b", "*.10.0.0.1",
			"https://example.com\\@evil.com/", "https://" })
	void unsafeAddressesAreRefused(String entered) {
		assertThrows(IllegalArgumentException.class, () -> RedirectAddress.parse(entered));
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://shop.nordicsdemo.com/callback", "https://a.b.nordicsdemo.com/", "https://SHOP.nordicsdemo.com",
			"https://shop.nordicsdemo.com:443/x?y=z" })
	void aWildcardDomainAllowsEverySubdomain(String requested) {
		assertTrue(matches("*.nordicsdemo.com", requested));
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://nordicsdemo.com/", "https://evilnordicsdemo.com/", "https://x.nordicsdemo.com.evil.com/",
			"https://x.nordicsdemo.com@evil.com/", "https://evil.com/.nordicsdemo.com", "https://evil.com?.nordicsdemo.com/",
			"https://evil.com#.nordicsdemo.com/", "https://evil.com\\.nordicsdemo.com/", "https://evil.com\\@x.nordicsdemo.com/",
			"http://x.nordicsdemo.com/", "https://x.nordicsdemo.com:8443/", "https://x.nordicsdemo.com/#a", "https://.nordicsdemo.com/",
			"https://x..nordicsdemo.com/", "//x.nordicsdemo.com/", "https:/x.nordicsdemo.com/", "https://x.nordicsdemo.com/a\r\nb",
			" https://x.nordicsdemo.com/", "https://x.nordicsdemo.com./", "https://evil.com%2f.nordicsdemo.com/",
			"https://x.nordicsdemo.com:/", "javascript://x.nordicsdemo.com/%0aalert(1)", "https://é.nordicsdemo.com/", "" })
	void nothingElseGetsThrough(String requested) {
		assertFalse(matches("*.nordicsdemo.com", requested));
	}

	@Test
	void pathsAreExactUnlessTheyEndInAWildcard() {
		assertTrue(matches("https://*.example.com/callback", "https://a.example.com/callback"));
		assertFalse(matches("https://*.example.com/callback", "https://a.example.com/callback/x"));
		assertFalse(matches("https://*.example.com/callback", "https://a.example.com/callback?x=y"));
		assertFalse(matches("https://a.example.com/callback", "https://a.example.com/Callback"));
		assertTrue(matches("https://a.example.com/cb?x=y", "https://a.example.com/cb?x=y"));
		assertTrue(matches("https://a.example.com/in/*", "https://a.example.com/in/deep/er?x=y"));
		for (String outside : new String[] { "/other", "/in", "/in/../other", "/in/%2e%2e/other", "/in/..%2fother", "/in/..", "/in/..%5cother" }) {
			assertFalse(matches("https://a.example.com/in/*", "https://a.example.com" + outside), outside);
		}
		assertFalse(matches("https://a.example.com/", null));
	}

	@Test
	void originsAreCompared() {
		assertTrue(RedirectAddress.parse("*.example.com").matchesOrigin("https://a.example.com"));
		assertTrue(RedirectAddress.parse("http://localhost:3000/cb").matchesOrigin("http://localhost:3000"));
		for (String other : new String[] { "https://example.com", "http://a.example.com", "https://a.example.com:8443", "null", "https://a.example.com/" }) {
			assertFalse(RedirectAddress.parse("*.example.com").matchesOrigin(other), other);
		}
	}
}
