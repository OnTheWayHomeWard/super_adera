package app.adera.payment.common;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;

public final class Times {

	private Times() {
	}

	/** A timestamp column read through JdbcClient's row maps (the driver may give Timestamp or OffsetDateTime). */
	public static Instant instant(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof Timestamp t) {
			return t.toInstant();
		}
		if (value instanceof OffsetDateTime o) {
			return o.toInstant();
		}
		if (value instanceof Instant i) {
			return i;
		}
		throw new IllegalArgumentException("not a timestamp: " + value.getClass());
	}

}
