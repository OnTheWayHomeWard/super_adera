package app.adera.partner.common;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/**
 * Opaque page cursor for newest-first lists: the last item's time and id (keyset paging, so new items never shift a page).
 * Encoded as base64url("time|id").
 */
public record Cursor(Instant at, String id) {

	public String encode() {
		return Base64.getUrlEncoder().withoutPadding().encodeToString((at.toString() + "|" + id).getBytes(StandardCharsets.UTF_8));
	}

	/** null for an empty value; 400 for a value that is not a cursor this service made. */
	public static Cursor parse(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			String s = new String(Base64.getUrlDecoder().decode(raw.trim()), StandardCharsets.UTF_8);
			int bar = s.indexOf('|');
			return new Cursor(Instant.parse(s.substring(0, bar)), s.substring(bar + 1));
		}
		catch (RuntimeException e) {
			throw ApiException.validation("cursor", "is not a cursor from a previous page");
		}
	}

}
