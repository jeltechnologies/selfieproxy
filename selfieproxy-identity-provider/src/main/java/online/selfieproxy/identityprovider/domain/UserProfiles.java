package online.selfieproxy.identityprovider.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Turns what was typed for a user's email, names and attributes into what is stored. */
public final class UserProfiles {

	private static final Pattern EMAIL = Pattern.compile("[^\\s@/]+@[^\\s@/]+");
	private static final Pattern WHOLE_NUMBER = Pattern.compile("0|-?[1-9][0-9]{0,15}");
	/** The largest whole number JavaScript reads exactly. */
	private static final long MAX_NUMBER = (1L << 53) - 1;

	private UserProfiles() {
	}

	public static boolean isEmail(String value) {
		return EMAIL.matcher(value).matches();
	}

	public static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.trim();
	}

	/**
	 * Attributes are never refused, only an entry without a name is dropped. A value typed as a plain whole
	 * number becomes a number, since that is how it has to appear in the token; all other text, such as 007
	 * or 1.5, stays as typed.
	 */
	public static Map<String, Object> attributes(Map<String, Object> input) {
		Map<String, Object> result = new LinkedHashMap<>();
		input.forEach((name, value) -> {
			String trimmed = blankToNull(name);
			if (trimmed != null) {
				result.put(trimmed, value instanceof String text ? typed(text) : value);
			}
		});
		return result;
	}

	private static Object typed(String text) {
		String trimmed = text.trim();
		if (!WHOLE_NUMBER.matcher(trimmed).matches()) {
			return text;
		}
		long number = Long.parseLong(trimmed);
		if (Math.abs(number) > MAX_NUMBER) {
			return text;
		}
		return number == (int) number ? (Object) (int) number : (Object) number;
	}
}
