package app.adera.payment.common;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Small helpers for reading loosely typed JSON bodies (Map) with precise error messages. */
public final class Fields {

	public static final Set<String> CURRENCIES = Set.of("USD", "ETB");

	private Fields() {
	}

	public static void onlyKnown(Map<String, Object> body, Set<String> known, Map<String, String> errors) {
		for (String key : body.keySet()) {
			if (!known.contains(key)) {
				errors.put(key, "unknown field");
			}
		}
	}

	/** A whole number (JSON integer), or null when absent. Decimals and strings are refused. */
	public static Long longValue(Object value) {
		if (value instanceof Integer i) {
			return i.longValue();
		}
		if (value instanceof Long l) {
			return l;
		}
		if (value instanceof java.math.BigInteger b && b.bitLength() < 63) {
			return b.longValue();
		}
		return null;
	}

	public static String string(Object value, int min, int max) {
		if (!(value instanceof String s)) {
			return null;
		}
		String t = s.trim();
		return t.length() >= min && t.length() <= max ? t : null;
	}

	public static UUID uuid(Object value) {
		if (value == null) {
			return null;
		}
		try {
			return UUID.fromString(String.valueOf(value));
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	public static String currency(Object value) {
		return value instanceof String s && CURRENCIES.contains(s.toUpperCase(java.util.Locale.ROOT)) ? s.toUpperCase(java.util.Locale.ROOT) : null;
	}

	/** No control characters (they break CSV exports, logs and receipts). */
	public static boolean printable(String s) {
		return s != null && s.chars().noneMatch(c -> c < 0x20 || c == 0x7F);
	}

}
