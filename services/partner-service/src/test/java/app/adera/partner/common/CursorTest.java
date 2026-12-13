package app.adera.partner.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class CursorTest {

	@Test
	void roundTripAndGarbage() {
		Cursor c = new Cursor(Instant.parse("2026-12-14T10:15:30.123456Z"), "u_p_abc|def");
		assertThat(Cursor.parse(c.encode())).isEqualTo(c);
		assertThat(Cursor.parse(null)).isNull();
		assertThat(Cursor.parse(" ")).isNull();
		assertThatThrownBy(() -> Cursor.parse("garbage")).isInstanceOf(ApiException.class);
	}

}
