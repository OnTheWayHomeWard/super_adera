package app.adera.payment.stripe;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stands in for Stripe when no secret key is configured: nothing leaves the machine, state lives in memory (gone on restart).
 * It behaves like Stripe's test mode for the cards the tests use. The "user entering a card" step, which really happens in the
 * Stripe SDK on the phone, is {@link #confirm} (reached through {@code POST /dev/fake-stripe/payment-intents/{id}/confirm}):
 * <pre>
 * pm_card_visa, 4242424242424242                         -> succeeded (visa 4242)
 * pm_card_mastercard, 5555555555554444                   -> succeeded (mastercard 4444)
 * pm_card_chargeDeclined, 4000000000000002               -> declined (card_declined / generic_decline)
 * pm_card_chargeDeclinedInsufficientFunds, 4000000000009995 -> declined (insufficient_funds)
 * pm_card_threeDSecure2Required, 4000002500003155        -> requires_action; then authenticate(id, true|false)
 * </pre>
 * Connect (Accounts v2): a new account is restricted; it counts as onboarded (stripe_transfers and payouts active) once an
 * onboarding link was created for it. Transfers succeed to accounts whose stripe_transfers is active and are refused
 * (insufficient_capabilities_for_transfer) otherwise; unknown destinations are refused (no_such_destination). Tests can switch an
 * account's transfers on or off ({@link #setTransfersActive}) and make the next transfers fail ({@link #failNextTransfers}).
 */
public class FakeStripeGateway implements StripeGateway {

	private record Card(String brand, String last4, String outcome, String errorCode) {
	}

	private static final Map<String, Card> CARDS = new HashMap<>();

	static {
		Card visa = new Card("visa", "4242", "succeeded", null);
		Card mastercard = new Card("mastercard", "4444", "succeeded", null);
		Card declined = new Card("visa", "0002", "declined", "generic_decline");
		Card funds = new Card("visa", "9995", "declined", "insufficient_funds");
		Card threeDs = new Card("visa", "3155", "requires_action", null);
		for (String k : new String[] { "pm_card_visa", "4242424242424242", "pm_card_bypassPending", "4000000000000077" }) {
			CARDS.put(k, visa);
		}
		CARDS.put("pm_card_mastercard", mastercard);
		CARDS.put("5555555555554444", mastercard);
		for (String k : new String[] { "pm_card_chargeDeclined", "pm_card_visa_chargeDeclined", "4000000000000002" }) {
			CARDS.put(k, declined);
		}
		CARDS.put("pm_card_chargeDeclinedInsufficientFunds", funds);
		CARDS.put("4000000000009995", funds);
		for (String k : new String[] { "pm_card_threeDSecure2Required", "pm_card_authenticationRequired", "4000002500003155", "4000002760003184" }) {
			CARDS.put(k, threeDs);
		}
	}

	private final Map<String, Intent> intents = new ConcurrentHashMap<>();
	private final Map<String, String> idempotency = new ConcurrentHashMap<>();
	private final Map<String, Account> accounts = new ConcurrentHashMap<>();
	private final Map<String, Map<String, Object>> transfers = new ConcurrentHashMap<>();
	private final java.util.concurrent.atomic.AtomicInteger failNext = new java.util.concurrent.atomic.AtomicInteger();
	private volatile StripeFailure failWith;

	@Override
	public String mode() {
		return "fake";
	}

	@Override
	public Intent createPaymentIntent(long amount, String currency, String description, Map<String, String> metadata, String idempotencyKey) {
		if ("USD".equals(currency) && amount < 50) {
			throw new StripeFailure("amount_too_small", "Amount must be at least $0.50 usd", false, null);
		}
		String id = idempotency.computeIfAbsent("pi:" + idempotencyKey, k -> {
			String pi = "pi_fake_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
			intents.put(pi, new Intent(pi, "requires_payment_method", pi + "_secret_fake", amount, currency, null, null, null, null, Map.copyOf(metadata), null));
			return pi;
		});
		return intents.get(id);
	}

	@Override
	public Intent retrievePaymentIntent(String id) {
		Intent intent = intents.get(id);
		if (intent == null) {
			throw new StripeFailure("resource_missing", "No such payment_intent: " + id, false, null);
		}
		return intent;
	}

	@Override
	public Intent cancelPaymentIntent(String id) {
		Intent intent = retrievePaymentIntent(id);
		if ("succeeded".equals(intent.status()) || "canceled".equals(intent.status())) {
			throw new StripeFailure("payment_intent_unexpected_state", "cannot cancel a " + intent.status() + " PaymentIntent", false, null);
		}
		return put(intent, "canceled", intent.cardBrand(), intent.cardLast4(), intent.errorCode(), intent.errorMessage());
	}

	/** The user enters a card in the payment sheet and confirms. Unknown cards are refused like Stripe does (invalid_request). */
	public Intent confirm(String id, String paymentMethod) {
		Intent intent = retrievePaymentIntent(id);
		if (!"requires_payment_method".equals(intent.status()) && !"requires_confirmation".equals(intent.status())) {
			throw new StripeFailure("payment_intent_unexpected_state", "the PaymentIntent is " + intent.status(), false, null);
		}
		Card card = CARDS.get(paymentMethod);
		if (card == null) {
			throw new StripeFailure("resource_missing", "unknown test card " + paymentMethod, false, null);
		}
		return switch (card.outcome()) {
			case "succeeded" -> put(intent, "succeeded", card.brand(), card.last4(), null, null);
			case "requires_action" -> put(intent, "requires_action", card.brand(), card.last4(), null, null);
			default -> put(intent, "requires_payment_method", card.brand(), card.last4(), card.errorCode(), "Your card was declined.");
		};
	}

	/** The 3-D Secure screen: the user passes or fails the bank's check. */
	public Intent authenticate(String id, boolean pass) {
		Intent intent = retrievePaymentIntent(id);
		if (!"requires_action".equals(intent.status())) {
			throw new StripeFailure("payment_intent_unexpected_state", "the PaymentIntent is " + intent.status(), false, null);
		}
		return pass ? put(intent, "succeeded", intent.cardBrand(), intent.cardLast4(), null, null)
				: put(intent, "requires_payment_method", intent.cardBrand(), intent.cardLast4(), "payment_intent_authentication_failure",
						"The card could not be authenticated.");
	}

	@Override
	public String createRecipientAccount(NewAccount account, String idempotencyKey) {
		if (account.country() == null || !account.country().matches("^[A-Za-z]{2}$")) {
			throw new StripeFailure("invalid_fields", "identity.country must be a 2-letter country code", false, null);
		}
		return idempotency.computeIfAbsent("acct:" + idempotencyKey, k -> {
			String id = "acct_fake_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
			accounts.put(id, new Account(id, "restricted", "restricted", true));
			return id;
		});
	}

	@Override
	public String createAccountLink(String accountId, String returnUrl, String refreshUrl) {
		retrieveAccount(accountId);
		accounts.put(accountId, new Account(accountId, "active", "active", false));
		return returnUrl + (returnUrl.contains("?") ? "&" : "?") + "fake_onboarding=complete";
	}

	@Override
	public Account retrieveAccount(String accountId) {
		Account a = accounts.get(accountId);
		if (a == null) {
			throw new StripeFailure("resource_missing", "No such account: " + accountId, false, null);
		}
		return a;
	}

	/** Tests: the account finished (true) or lost (false) Stripe's verification. */
	public void setTransfersActive(String accountId, boolean active) {
		retrieveAccount(accountId);
		accounts.put(accountId, new Account(accountId, active ? "active" : "restricted", active ? "active" : "restricted", !active));
	}

	/** Tests: the next {@code n} transfers fail with this (temporary or not); 0 clears it. */
	public void failNextTransfers(int n, StripeFailure failure) {
		failWith = failure;
		failNext.set(n);
	}

	@Override
	public String createTransfer(TransferRequest t) {
		if (failNext.get() > 0 && failNext.getAndDecrement() > 0) {
			throw failWith;
		}
		return idempotency.computeIfAbsent("tr:" + t.idempotencyKey(), k -> {
			Account a = accounts.get(t.destination());
			if (a == null) {
				throw new StripeFailure("no_such_destination", "No such destination: '" + t.destination() + "'", false, null,
						"No such destination: '" + t.destination() + "'");
			}
			if (!a.transfersActive()) {
				throw new StripeFailure("insufficient_capabilities_for_transfer", "the destination account cannot receive transfers", false, null,
						"Your destination account needs to have the configurations.recipient.capabilities.stripe_balance.stripe_transfers capability enabled.");
			}
			String id = "tr_fake_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
			Map<String, Object> transfer = new HashMap<>();
			transfer.put("amount", t.amount());
			transfer.put("currency", t.currency());
			transfer.put("destination", t.destination());
			transfer.put("sourceTransaction", t.sourceTransaction());
			transfer.put("transferGroup", t.transferGroup());
			transfer.put("idempotencyKey", t.idempotencyKey());
			transfers.put(id, transfer);
			return id;
		});
	}

	@Override
	public String findTransfer(String transferGroup, String destination) {
		return transfers.entrySet().stream().filter(e -> transferGroup.equals(e.getValue().get("transferGroup")) && destination.equals(e.getValue().get("destination")))
			.map(Map.Entry::getKey).findFirst().orElse(null);
	}

	public Map<String, Object> transfer(String id) {
		return transfers.get(id);
	}

	/** Tests: every transfer made so far (id -> fields). */
	public Map<String, Map<String, Object>> transfers() {
		return Map.copyOf(transfers);
	}

	private Intent put(Intent i, String status, String brand, String last4, String errorCode, String errorMessage) {
		String charge = "succeeded".equals(status) ? "ch_fake_" + i.id().substring(Math.max(0, i.id().length() - 16)) : i.chargeId();
		Intent next = new Intent(i.id(), status, i.clientSecret(), i.amount(), i.currency(), brand, last4, errorCode, errorMessage, i.metadata(), charge);
		intents.put(i.id(), next);
		return next;
	}

}
