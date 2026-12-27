package online.selfieproxy.identityprovider.web;

/** What anyone can send, made safe for one line in the log. */
final class LogText {

	private LogText() {
	}

	static String of(String sent) {
		if (sent == null) {
			return "(none)";
		}
		String plain = sent.replaceAll("[^ -~]", "?");
		return plain.length() > 200 ? plain.substring(0, 200) + "..." : plain;
	}
}
