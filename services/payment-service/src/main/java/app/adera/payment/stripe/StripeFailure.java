package app.adera.payment.stripe;

/**
 * The provider refused or could not be reached. {@code temporary}: worth retrying later (network, rate limit, Stripe 5xx);
 * otherwise the request itself was refused ({@code code} is Stripe's error code, e.g. amount_too_small, balance_insufficient,
 * insufficient_capabilities_for_transfer). {@code providerMessage}: Stripe's own explanation (staff see it), may be null.
 */
public class StripeFailure extends RuntimeException {

	private final String code;
	private final boolean temporary;
	private final String providerMessage;

	public StripeFailure(String code, String message, boolean temporary, Throwable cause) {
		this(code, message, temporary, cause, null);
	}

	public StripeFailure(String code, String message, boolean temporary, Throwable cause, String providerMessage) {
		super(message, cause);
		this.code = code == null ? "provider_error" : code;
		this.temporary = temporary;
		this.providerMessage = providerMessage;
	}

	public String code() {
		return code;
	}

	public boolean temporary() {
		return temporary;
	}

	/** Stripe's message when it gave one, else this failure's message. */
	public String providerMessage() {
		return providerMessage != null && !providerMessage.isBlank() ? providerMessage : getMessage();
	}

}
