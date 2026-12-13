package app.adera.payment.payment;

import java.util.Set;

/**
 * How a payment's status follows its Stripe PaymentIntent. Pure (no I/O) so every transition is unit-tested.
 *
 * <pre>
 *                checkout (intent created)        user confirms in the payment sheet
 * CREATED ----------------------------------------> REQUIRES_ACTION (3-D Secure) ---> SUCCEEDED
 *    |  \                                              |                         \--> FAILED
 *    |   \--> PROCESSING (bank still deciding) --------+--> SUCCEEDED | FAILED
 *    |--> SUCCEEDED
 *    |--> FAILED   (declined, and the super app said the user is done: confirm), or the intent was canceled
 *    '--> EXPIRED  (nobody paid before expiresAt)
 * </pre>
 * SUCCEEDED is final. FAILED and EXPIRED are final too, except that Stripe saying "succeeded" always wins: if money was really
 * taken (a late 3-D Secure, a race with expiry) the payment becomes SUCCEEDED and is recorded, never lost.
 * A decline reported by a webhook while the user is still in the payment sheet (they may try another card on the same intent)
 * only records the error; FAILED comes when the super app calls confirm after the sheet closed, or at expiry.
 */
public final class PaymentStateMachine {

	public enum Source {
		/** POST /api/v1/payments/{id}/confirm: the payment sheet is closed, the outcome is final for the user. */
		CONFIRM,
		/** A Stripe webhook or the reconcile job: the user may still be in the sheet. */
		OBSERVED
	}

	public static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "EXPIRED");

	/** {@code status}: the payment's next status. {@code recordFailure}: keep the intent's error code on the payment. */
	public record Decision(String status, boolean recordFailure) {

		public boolean changes(String current) {
			return !status.equals(current);
		}

	}

	private PaymentStateMachine() {
	}

	public static Decision next(String current, String intentStatus, boolean intentHasError, Source source) {
		if ("SUCCEEDED".equals(current)) {
			return new Decision(current, false);
		}
		if ("succeeded".equals(intentStatus)) {
			return new Decision("SUCCEEDED", false);
		}
		if (TERMINAL.contains(current)) {
			return new Decision(current, false);
		}
		return switch (intentStatus == null ? "" : intentStatus) {
			case "processing", "requires_capture" -> new Decision("PROCESSING", false);
			case "requires_action", "requires_confirmation" -> new Decision("REQUIRES_ACTION", false);
			case "canceled" -> new Decision("FAILED", true);
			case "requires_payment_method" -> {
				if (!intentHasError) {
					yield new Decision("CREATED".equals(current) ? current : "CREATED", false);
				}
				yield source == Source.CONFIRM ? new Decision("FAILED", true) : new Decision(current, true);
			}
			default -> new Decision(current, false);
		};
	}

}
