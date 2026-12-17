package app.adera.payment.payout.local;

import java.util.Map;
import java.util.UUID;

/**
 * Pays a partner's ETB money to their bank account through a local provider (bank B2B/B2C, Chapa, telebirr ... later). Chosen with
 * LOCAL_PAYOUT_PROVIDER; today only {@code placeholder} exists ({@link PlaceholderLocalPayoutProvider}: staff pay by hand).
 * <p>
 * {@link #initiate} is called once per payout (again only after a definite refusal), with the payout id as the idempotency key a real
 * provider must honour; {@link #status} is polled while a payout is {@code PENDING} at the provider.
 */
public interface LocalPayoutProvider {

	/** One payout: {@code account} is the payout account as recorded on the payout (bank code and name, account number, holder). */
	record Payout(UUID payoutId, UUID partnerId, UUID appId, UUID paymentId, String currency, long amount, Map<String, Object> account) {
	}

	/**
	 * {@code status}: PAID (money sent; {@code reference} is the provider's), PENDING (accepted, not final yet: poll {@link #status}
	 * with {@code reference}), PENDING_MANUAL (nothing sent: staff pay by hand and mark it paid), FAILED (refused; {@code message} says
	 * why, the money goes back to the app's available balance and the payout is retried later).
	 */
	record Result(String status, String reference, String message) {

		public static Result manual() {
			return new Result("PENDING_MANUAL", null, null);
		}

	}

	/** The name recorded on the payout (withdrawal.provider). */
	String name();

	/** Starts the payout. A thrown exception means "could not reach the provider": retried later with the same payout id. */
	Result initiate(Payout payout);

	/** Where a PENDING payout stands now. */
	Result status(String reference);

}
