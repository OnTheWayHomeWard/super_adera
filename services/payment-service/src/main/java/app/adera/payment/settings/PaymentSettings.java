package app.adera.payment.settings;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Staff-controlled money settings. {@code feeBps}: per currency, per method, in basis points (500 = 5%).
 * {@code minWithdrawalMinor}: per currency, in minor units.
 */
public record PaymentSettings(boolean stripeEnabled, boolean paymentsKillAll, int holdDays, Map<String, Map<String, Integer>> feeBps,
		Map<String, Long> minWithdrawalMinor, UUID updatedBy, Instant updatedAt) {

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
