package app.adera.payment.common;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/** Keyset paging over (created_at DESC, id DESC): an opaque token naming the last row of the previous page. */
public record Cursor(Instant at, UUID id) {

	public String encode() {
		String raw = at.getEpochSecond() + "." + at.getNano() + "|" + id;
		return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
	}

	public static Cursor decode(String token) {
		if (token == null || token.isBlank()) {
			return null;
		}
		try {
			String raw = new String(Base64.getUrlDecoder().decode(token.trim()), StandardCharsets.UTF_8);
			String[] parts = raw.split("\\|", 2);
			String[] time = parts[0].split("\\.", 2);
			return new Cursor(Instant.ofEpochSecond(Long.parseLong(time[0]), Long.parseLong(time[1])), UUID.fromString(parts[1]));
		}
		catch (RuntimeException e) {
			throw ApiException.validation("cursor", "is not a cursor this API returned");
		}
	}

}
