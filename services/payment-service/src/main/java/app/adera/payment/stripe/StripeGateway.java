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
			String errorMessage, Map<String, String> metadata, String chargeId) {
	}

	/**
	 * A partner's connected account (Accounts v2, recipient configuration). {@code transfersStatus} / {@code payoutsStatus}: Stripe's
	 * status of configuration.recipient.capabilities.stripe_balance.stripe_transfers / .payouts (active, pending, restricted,
	 * unsupported). Transfers can be sent once stripe_transfers is active; Stripe pays the partner's bank once payouts is active.
	 * {@code requirementsDue}: Stripe still waits for the partner to give information (the onboarding is not finished).
	 */
	record Account(String id, String transfersStatus, String payoutsStatus, boolean requirementsDue) {

		public boolean transfersActive() {
			return "active".equals(transfersStatus);
		}

		public boolean payoutsActive() {
			return "active".equals(payoutsStatus);
		}

	}

	/**
	 * A new connected account. {@code country}: ISO 3166-1 alpha-2 of the partner company (Stripe wants it lower case, implementations
	 * convert). {@code email} and {@code displayName} may be null.
	 */
	record NewAccount(String country, String email, String displayName, Map<String, String> metadata) {
	}

	/**
	 * A transfer from our Stripe balance to a connected account. {@code sourceTransaction}: the charge the money came from (lets the
	 * transfer go out before the charge's funds are available; null for a transfer from the balance). {@code transferGroup}: ties
	 * the transfer to our payment (may be null).
	 */
	record TransferRequest(long amount, String currency, String destination, String sourceTransaction, String transferGroup, Map<String, String> metadata,
			String idempotencyKey) {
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

	/**
	 * Creates the partner's connected account with Accounts v2 (POST /v2/core/accounts): Express dashboard, Adera collects fees and
	 * carries losses, recipient configuration asking for stripe_transfers. Returns the account id (acct_...).
	 */
	String createRecipientAccount(NewAccount account, String idempotencyKey);

	/** A one-time onboarding link (Stripe-hosted, POST /v2/core/account_links, use case account_onboarding). */
	String createAccountLink(String accountId, String returnUrl, String refreshUrl);

	/** GET /v2/core/accounts/{id} with the recipient configuration and requirements. */
	Account retrieveAccount(String accountId);

	/** Moves money from our Stripe balance to a connected account (v1 POST /v1/transfers). Returns the transfer id. */
	String createTransfer(TransferRequest transfer);

	/**
	 * A transfer already made to this account in this transfer group (GET /v1/transfers), or null. Asked before a payout is sent
	 * again, so a transfer whose answer was lost is found instead of made twice (idempotency keys only last 24 hours).
	 */
	String findTransfer(String transferGroup, String destination);

}
