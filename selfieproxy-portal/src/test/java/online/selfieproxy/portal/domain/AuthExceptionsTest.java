package online.selfieproxy.portal.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A wrong rule here either blocks a legitimate exception or lets through one that quietly turns a
 * protected Server's gate off, so both directions are worth pinning down.
 */
class AuthExceptionsTest {

	@Test
	void normalizeTidiesAPatternAndLeavesOutABlankOne() {
		assertEquals("/static/*", AuthExceptions.normalize("  /static/* "));
		assertEquals("/a/*/b*", AuthExceptions.normalize("/a/***/b**"));
		assertNull(AuthExceptions.normalize("   "));
		assertNull(AuthExceptions.normalize(null));
	}

	@Test
	void theSameAddressTwiceIsRejected() {
		assertEquals(List.of("Authentication exception \"/a\" can only be added once."),
				AuthExceptions.validate(List.of("/a", "/b", "/a")));
	}

	@Test
	void ordinaryPatternsAreAccepted() {
		assertEquals(List.of(), AuthExceptions.validate(
				List.of("/login", "/login*.*", "/static/*", "/api/v1/*/health")));
	}

	@Test
	void aPatternMustBeRooted() {
		List<String> errors = AuthExceptions.validate(List.of("login*"));
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).contains("must start with a slash"), errors.get(0));
	}

	/** The one case that would silently replace the method of the server. */
	@Test
	void aPatternMatchingEveryPathIsRejected() {
		for (String pattern : List.of("/", "/*", "/**")) {
			List<String> errors = AuthExceptions.validate(List.of(AuthExceptions.normalize(pattern)));
			assertEquals(1, errors.size(), pattern);
			assertTrue(errors.get(0).contains("covers the whole server"), pattern);
		}
	}

	@Test
	void spacesAndControlCharactersAreRejected() {
		assertTrue(AuthExceptions.validate(List.of("/my page")).get(0).contains("cannot contain spaces"));
		assertTrue(AuthExceptions.validate(List.of("/page\tx")).get(0).contains("cannot contain spaces"));
	}

	@Test
	void overlongAndOvernumerousListsAreRejected() {
		String tooLong = "/" + "a".repeat(AuthExceptions.MAX_LENGTH);
		assertTrue(AuthExceptions.validate(List.of(tooLong)).get(0).contains("cannot be longer than"));

		List<String> tooMany = java.util.stream.IntStream.rangeClosed(0, AuthExceptions.MAX_ENTRIES)
				.mapToObj(i -> "/p" + i)
				.toList();
		assertTrue(AuthExceptions.validate(tooMany).get(0).contains("Up to " + AuthExceptions.MAX_ENTRIES));
	}
}
