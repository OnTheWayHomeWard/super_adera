package app.adera.payment.stripe;

/**
 * The provider refused or could not be reached. {@code temporary}: worth retrying later (network, rate limit, Stripe 5xx);
 * otherwise the request itself was refused ({@code code} is Stripe's error code, e.g. amount_too_small, balance_insufficient).
 */
public class StripeFailure extends RuntimeException {

	private final String code;
	private final boolean temporary;

	public StripeFailure(String code, String message, boolean temporary, Throwable cause) {
		super(message, cause);
		this.code = code == null ? "provider_error" : code;
		this.temporary = temporary;
	}

	public String code() {
		return code;
	}

	public boolean temporary() {
		return temporary;
	}

}
