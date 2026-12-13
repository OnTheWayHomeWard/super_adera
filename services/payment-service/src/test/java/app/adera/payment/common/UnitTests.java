package app.adera.payment.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import app.adera.payment.settings.PaymentSettings;
import org.junit.jupiter.api.Test;

class UnitTests {

	@Test
	void feesAreBasisPointsRoundedHalfUpAndNeverMoreThanTheAmount() {
		assertThat(PaymentSettings.fee(10_000, 500)).isEqualTo(500);
		assertThat(PaymentSettings.fee(1_999, 500)).isEqualTo(100); // 99.95 -> 100
		assertThat(PaymentSettings.fee(1_990, 500)).isEqualTo(100); // 99.5 -> 100
		assertThat(PaymentSettings.fee(1_989, 500)).isEqualTo(99);  // 99.45 -> 99
		assertThat(PaymentSettings.fee(1, 500)).isZero();
		assertThat(PaymentSettings.fee(100, 0)).isZero();
		assertThat(PaymentSettings.fee(100, 10_000)).isEqualTo(100);
	}

	@Test
	void csvCellsAreQuotedAndFormulasDefused() {
		assertThat(Csv.row(Arrays.asList("a", "b,c", "say \"hi\"", null, 5))).isEqualTo("a,\"b,c\",\"say \"\"hi\"\"\",,5\r\n");
		assertThat(Csv.row(List.of("=HYPERLINK(\"x\")", "+1", "-2", "@cmd"))).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\",'+1,'-2,'@cmd\r\n");
		assertThat(Csv.row(List.of(-5L))).isEqualTo("-5\r\n"); // numbers are numbers
		assertThat(Csv.money(12_345L)).isEqualTo("123.45");
		assertThat(Csv.money(-5L)).isEqualTo("-0.05");
	}

	@Test
	void cursorsRoundTripAndGarbageIsAValidationError() {
		Cursor c = new Cursor(Instant.parse("2026-12-14T10:15:30.123456Z"), UUID.randomUUID());
		assertThat(Cursor.decode(c.encode())).isEqualTo(c);
		assertThat(Cursor.decode(null)).isNull();
		assertThatThrownBy(() -> Cursor.decode("not-a-cursor")).isInstanceOf(ApiException.class).hasMessage("validation_failed");
	}

	@Test
	void accountNumbersAreMaskedToTheLastFour() {
		assertThat(Masking.account("1000123456789")).isEqualTo("****6789");
		assertThat(Masking.account("12")).isEqualTo("****12");
		assertThat(Masking.account(null)).isNull();
	}

}
