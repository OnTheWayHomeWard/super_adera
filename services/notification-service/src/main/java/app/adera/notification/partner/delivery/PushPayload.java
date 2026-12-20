package app.adera.notification.partner.delivery;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code data} map of a push message. FCM only carries string values, so the partner's {@code data} is converted:
 * text stays as it is, numbers and booleans become their JSON text, and objects and arrays become JSON strings (never
 * Java's {@code {a=1}} form). A {@code null} value is left out (FCM refuses null). The server adds
 * {@code notificationId} and {@code appId}, and the app's face: {@code appName}, {@code appSlug}, {@code appLogoUrl},
 * {@code appBrandColor} (each only when known), plus {@code pushTitle} and {@code pushBody} (the rendered text again), so a phone that draws the
 * notification itself (Android data-only mode) has everything. Partners may not use these names (refused at acceptance),
 * nor the names FCM reserves.
 */
public final class PushPayload {

	/** Added by the server to every push. */
	public static final Set<String> SERVER_KEYS = Set.of("notificationId", "appId", "appName", "appSlug", "appLogoUrl", "appBrandColor",
			"pushTitle", "pushBody");

	private PushPayload() {
	}

	/** @return a message per problem key, or null when every key is acceptable */
	public static String reservedKeyProblem(String key) {
		if (SERVER_KEYS.contains(key)) {
			return "'" + key + "' is added by Adera to every push; choose another name";
		}
		String lower = key.toLowerCase(Locale.ROOT);
		if (lower.equals("from") || lower.equals("message_type") || lower.startsWith("google") || lower.startsWith("gcm")) {
			return "'" + key + "' is reserved by Firebase Cloud Messaging; choose another name";
		}
		return null;
	}

	public static Map<String, String> build(Map<String, Object> data, UUID notificationId, UUID appId, JsonMapper mapper) {
		return build(data, notificationId, appId, null, null, null, mapper);
	}

	public static Map<String, String> build(Map<String, Object> data, UUID notificationId, UUID appId, AppBrandClient.Brand brand,
			String title, String body, JsonMapper mapper) {
		Map<String, String> out = new LinkedHashMap<>();
		data.forEach((k, v) -> {
			if (v == null) {
				return;
			}
			out.put(k, v instanceof CharSequence || v instanceof Number || v instanceof Boolean ? String.valueOf(v) : mapper.writeValueAsString(v));
		});
		out.put("notificationId", notificationId.toString());
		out.put("appId", appId.toString());
		if (brand != null) {
			putIfPresent(out, "appName", brand.name());
			putIfPresent(out, "appSlug", brand.slug());
			putIfPresent(out, "appLogoUrl", brand.logoUrl());
			putIfPresent(out, "appBrandColor", brand.brandColor());
		}
		putIfPresent(out, "pushTitle", title);
		putIfPresent(out, "pushBody", body);
		return out;
	}

	private static void putIfPresent(Map<String, String> out, String key, String value) {
		if (value != null && !value.isBlank()) {
			out.put(key, value);
		}
	}

}
