package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;

import org.junit.jupiter.api.Test;

class PasswordPolicyTest {

	private final PasswordPolicy policy = new PasswordPolicy();

	@Test
	void theAdminNeedsALongerPasswordThanAUser() {
		assertEquals(List.of(), policy.validate("Abcdefgh12", "Abcdefgh12", false));
		assertFalse(policy.validate("Abcdefg12", "Abcdefg12", false).isEmpty());
		assertEquals(List.of(), policy.validate("Abcdefghij12", "Abcdefghij12", true));
		assertFalse(policy.validate("Abcdefghi12", "Abcdefghi12", true).isEmpty());
	}

	@Test
	void theOtherRulesAreTheSame() {
		for (boolean admin : new boolean[] {true, false}) {
			for (String refused : List.of("abcdefghijk12", "ABCDEFGHIJK12", "Abcdefghijklm", "Abcdef ghijk12")) {
				assertFalse(policy.validate(refused, refused, admin).isEmpty(), refused);
			}
			assertFalse(policy.validate("Abcdefghij12", "Abcdefghij13", admin).isEmpty());
		}
	}
}
