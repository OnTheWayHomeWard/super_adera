package app.adera.payment.stripe;

import java.util.Map;

/**
 * What payment-service needs from the card provider. Two implementations: {@link StripeSdkGateway} (the real Stripe API, TEST or
 * live key) and {@link FakeStripeGateway} (no key configured: nothing leaves the machine; tests and local runs). Every call that
 * creates something takes an idempotency key, so a retry after a timeout never creates it twice.
 */
public interface StripeGateway {

	/**
	 * A PaymentIntent as far as we care. {@code status} is Stripe's: requires_payment_method, requires_confirmation, requires_action,
	 * processing, requires_capture, canceled, succeeded. {@code errorCode}/{@code errorMessage}: the last payment error (a decline).
	 */
	record Intent(String id, String status, String clientSecret, long amount, String currency, String cardBrand, String cardLast4, String errorCode,
			String errorMessage, Map<String, String> metadata) {
	}

	/** A Connect Express account's progress through onboarding. */
	record Account(String id, boolean detailsSubmitted, boolean payoutsEnabled, boolean chargesEnabled, String bankName, String bankLast4) {
	}

	/** "stripe" or "fake": shown in logs and the startup banner. */
	String mode();

	default boolean fake() {
		return "fake".equals(mode());
	}

	/** {@code currency} is ours (USD); Stripe wants it lower case, implementations convert. Card only (Apple Pay / Google Pay are cards). */
	Intent createPaymentIntent(long amount, String currency, String description, Map<String, String> metadata, String idempotencyKey);

	Intent retrievePaymentIntent(String id);

	Intent cancelPaymentIntent(String id);

	String createExpressAccount(String country, Map<String, String> metadata, String idempotencyKey);

	/** A one-time onboarding link (Stripe-hosted). */
	String createAccountLink(String accountId, String returnUrl, String refreshUrl);

	Account retrieveAccount(String accountId);

	/** Moves money from our Stripe balance to a connected account. Returns the transfer id. */
	String createTransfer(long amount, String currency, String destinationAccountId, Map<String, String> metadata, String idempotencyKey);

}
