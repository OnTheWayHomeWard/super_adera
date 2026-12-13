package app.adera.partner.common;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Small, shared field rules (one message per field, every problem at once). */
public final class Fields {

	public static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,255}\\.[^@\\s]{2,}$");
	public static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()-]{7,20}$");
	public static final Pattern COUNTRY = Pattern.compile("^[A-Z]{2}$");

	private Fields() {
	}

	public static void onlyKnown(Map<String, Object> body, Set<String> allowed, Map<String, String> errors) {
		for (String k : body.keySet()) {
			if (!allowed.contains(k)) {
				errors.put(k, "unknown field");
			}
		}
	}

	/** Optional text: null/blank -> null; longer than max -> error. A non-string value is an error. */
	public static String text(Map<String, Object> body, String key, int max, Map<String, String> errors) {
		Object v = body.get(key);
		if (v == null) {
			return null;
		}
		if (!(v instanceof String s)) {
			errors.put(key, "must be text");
			return null;
		}
		String t = s.strip();
		if (t.length() > max) {
			errors.put(key, "at most " + max + " characters");
			return null;
		}
		return t.isEmpty() ? null : t;
	}

	public static String required(Map<String, Object> body, String key, int max, Map<String, String> errors) {
		String t = text(body, key, max, errors);
		if (t == null && !errors.containsKey(key)) {
			errors.put(key, "required");
		}
		return t;
	}

	public static String email(Map<String, Object> body, String key, boolean required, Map<String, String> errors) {
		String t = required ? required(body, key, 320, errors) : text(body, key, 320, errors);
		if (t == null) {
			return null;
		}
		t = t.toLowerCase(java.util.Locale.ROOT);
		if (!EMAIL.matcher(t).matches()) {
			errors.put(key, "must be a valid email address");
			return null;
		}
		return t;
	}

	public static String phone(Map<String, Object> body, String key, Map<String, String> errors) {
		String t = text(body, key, 30, errors);
		if (t != null && !PHONE.matcher(t).matches()) {
			errors.put(key, "must be a phone number like +251911234567");
			return null;
		}
		return t;
	}

	public static String website(Map<String, Object> body, String key, Map<String, String> errors) {
		String t = text(body, key, 300, errors);
		if (t != null && (!(t.startsWith("https://") || t.startsWith("http://")) || t.chars().anyMatch(Character::isWhitespace))) {
			errors.put(key, "must be a web address like https://example.com");
			return null;
		}
		return t;
	}

	public static void throwIfAny(Map<String, String> errors) {
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
	}

}
