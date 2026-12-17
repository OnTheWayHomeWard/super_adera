package app.adera.payment.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.settings.AppFeeService;
import app.adera.payment.settings.PaymentSettings;
import app.adera.payment.settings.SettingsService;
import org.junit.jupiter.api.Test;

class UnitTests {

	@Test
	void automaticPayoutsAreOnUnlessSwitchedOffForTheCurrency() {
		PaymentSettings s = new PaymentSettings(true, false, 7, Map.of(), Map.of(), Map.of("ETB", false), null, Instant.now());
		assertThat(s.autoPayout("USD")).isTrue();
		assertThat(s.autoPayout("ETB")).isFalse();
		assertThat(new PaymentSettings(true, false, 7, Map.of(), Map.of(), null, null, Instant.now()).autoPayout("ETB")).isTrue();
	}

	@Test
	void thePlaceholderLocalProviderLeavesEveryPayoutToStaff() {
		var provider = new app.adera.payment.payout.local.PlaceholderLocalPayoutProvider();
		assertThat(provider.name()).isEqualTo("placeholder");
		var r = provider.initiate(new app.adera.payment.payout.local.LocalPayoutProvider.Payout(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
				UUID.randomUUID(), "ETB", 190_000, Map.of("accountNumber", "1000123456789")));
		assertThat(r.status()).isEqualTo("PENDING_MANUAL");
		assertThat(r.reference()).isNull();
	}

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
	void anAppsOwnFeeWinsOverTheGeneralFeeOnlyWhereItIsSet() {
		Map<String, Map<String, Integer>> general = Map.of("USD", Map.of("card", 500), "ETB", Map.of("card", 500));
		assertThat(AppFeeService.effective(general, Map.of())).isEqualTo(general);
		assertThat(AppFeeService.effective(general, Map.of("USD", Map.of("card", 450))))
			.isEqualTo(Map.of("USD", Map.of("card", 450), "ETB", Map.of("card", 500)));
		assertThat(AppFeeService.effective(general, Map.of("ETB", Map.of("card", 0)))).containsEntry("ETB", Map.of("card", 0));
		assertThat(general.get("USD").get("card")).isEqualTo(500); // the general map is not changed
	}

	@Test
	void feeMapsAreValidatedLikeTheGeneralSettings() {
		Map<String, String> errors = new LinkedHashMap<>();
		assertThat(SettingsService.readFeeBps(Map.of("usd", Map.of("card", 450)), errors)).isEqualTo(Map.of("USD", Map.of("card", 450)));
		assertThat(errors).isEmpty();
		for (Object bad : List.of(Map.of("USD", Map.of("card", 5001)), Map.of("USD", Map.of("card", -1)), Map.of("GBP", Map.of("card", 1)),
				Map.of("USD", Map.of("paypal", 1)), Map.of("USD", Map.of("card", 4.5)), Map.of("USD", 450), "5%")) {
			Map<String, String> e = new LinkedHashMap<>();
			SettingsService.readFeeBps(bad, e);
			assertThat(e).as(String.valueOf(bad)).containsKey("feeBps");
		}
		Map<String, String> e = new LinkedHashMap<>();
		assertThat(SettingsService.readFeeBps(Map.of("USD", Map.of("card", 0)), e)).isEqualTo(Map.of("USD", Map.of("card", 0)));
		assertThat(SettingsService.readFeeBps(Map.of("USD", Map.of("card", 5000)), e)).isEqualTo(Map.of("USD", Map.of("card", 5000)));
		assertThat(e).isEmpty();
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
