package app.adera.payment.settings;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Staff-controlled money settings. {@code feeBps}: per currency, per method, in basis points (500 = 5%).
 * {@code minWithdrawalMinor}: per currency, in minor units. {@code autoPayout}: per currency, whether a payment's net is paid out
 * to the partner automatically when it succeeds (default on); off = the money stays in the app's balance (manual withdrawals, with
 * the holding period {@code holdDays}).
 */
public record PaymentSettings(boolean stripeEnabled, boolean paymentsKillAll, int holdDays, Map<String, Map<String, Integer>> feeBps,
		Map<String, Long> minWithdrawalMinor, Map<String, Boolean> autoPayoutByCurrency, UUID updatedBy, Instant updatedAt) {

	/** On unless staff switched it off for this currency. */
	public boolean autoPayout(String currency) {
		return autoPayoutByCurrency == null || !Boolean.FALSE.equals(autoPayoutByCurrency.get(currency));
	}

	public int feeBps(String currency, String method) {
		Map<String, Integer> byMethod = feeBps.get(currency);
		Integer bps = byMethod == null ? null : byMethod.get(method);
		return bps == null ? 0 : bps;
	}

	public long minWithdrawal(String currency) {
		Long min = minWithdrawalMinor.get(currency);
		return min == null ? 1 : min;
	}

	/** Basis points of an amount, rounded half up, never more than the amount. */
	public static long fee(long amount, int bps) {
		long fee = (amount * bps + 5_000) / 10_000;
		return Math.min(fee, amount);
	}

}
