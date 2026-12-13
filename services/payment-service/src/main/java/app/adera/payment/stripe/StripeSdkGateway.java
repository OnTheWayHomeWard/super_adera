package app.adera.payment.stripe;

import java.util.Locale;
import java.util.Map;

import com.stripe.StripeClient;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.RateLimitException;
import com.stripe.exception.StripeException;
import com.stripe.model.BankAccount;
import com.stripe.model.Charge;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.AccountCreateParams;
import com.stripe.param.AccountLinkCreateParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.TransferCreateParams;

/** The real Stripe API through the official SDK (stripe-java). The secret key never leaves this object. */
public class StripeSdkGateway implements StripeGateway {

	private final StripeClient client;

	public StripeSdkGateway(String secretKey) {
		this(StripeClient.builder().setApiKey(secretKey).setMaxNetworkRetries(2).setConnectTimeout(10_000).setReadTimeout(30_000).build());
	}

	/** For tests: a client pointed at a local stand-in (setApiBase). */
	public StripeSdkGateway(StripeClient client) {
		this.client = client;
	}

	@Override
	public String mode() {
		return "stripe";
	}

	@Override
	public Intent createPaymentIntent(long amount, String currency, String description, Map<String, String> metadata, String idempotencyKey) {
		PaymentIntentCreateParams.Builder params = PaymentIntentCreateParams.builder()
			.setAmount(amount)
			.setCurrency(currency.toLowerCase(Locale.ROOT))
			// cards (Apple Pay and Google Pay are card wallets on the same intent); no redirect-based methods, so no return_url is needed
			.setAutomaticPaymentMethods(PaymentIntentCreateParams.AutomaticPaymentMethods.builder().setEnabled(true)
				.setAllowRedirects(PaymentIntentCreateParams.AutomaticPaymentMethods.AllowRedirects.NEVER).build());
		if (description != null && !description.isBlank()) {
			params.setDescription(description);
		}
		metadata.forEach(params::putMetadata);
		return call(() -> intent(client.v1().paymentIntents().create(params.build(), RequestOptions.builder().setIdempotencyKey(idempotencyKey).build())));
	}

	@Override
	public Intent retrievePaymentIntent(String id) {
		return call(() -> intent(client.v1().paymentIntents().retrieve(id, PaymentIntentRetrieveParams.builder().addExpand("latest_charge").build())));
	}

	@Override
	public Intent cancelPaymentIntent(String id) {
		return call(() -> intent(client.v1().paymentIntents().cancel(id)));
	}

	@Override
	public String createExpressAccount(String country, Map<String, String> metadata, String idempotencyKey) {
		AccountCreateParams.Builder params = AccountCreateParams.builder().setType(AccountCreateParams.Type.EXPRESS).setCountry(country)
			.setCapabilities(AccountCreateParams.Capabilities.builder()
				.setTransfers(AccountCreateParams.Capabilities.Transfers.builder().setRequested(true).build()).build());
		metadata.forEach(params::putMetadata);
		return call(() -> client.v1().accounts().create(params.build(), RequestOptions.builder().setIdempotencyKey(idempotencyKey).build()).getId());
	}

	@Override
	public String createAccountLink(String accountId, String returnUrl, String refreshUrl) {
		return call(() -> client.v1().accountLinks().create(AccountLinkCreateParams.builder().setAccount(accountId).setReturnUrl(returnUrl)
			.setRefreshUrl(refreshUrl).setType(AccountLinkCreateParams.Type.ACCOUNT_ONBOARDING).build()).getUrl());
	}

	@Override
	public Account retrieveAccount(String accountId) {
		return call(() -> {
			com.stripe.model.Account a = client.v1().accounts().retrieve(accountId);
			String bankName = null;
			String last4 = null;
			if (a.getExternalAccounts() != null && a.getExternalAccounts().getData() != null && !a.getExternalAccounts().getData().isEmpty()
					&& a.getExternalAccounts().getData().get(0) instanceof BankAccount bank) {
				bankName = bank.getBankName();
				last4 = bank.getLast4();
			}
			return new Account(a.getId(), Boolean.TRUE.equals(a.getDetailsSubmitted()), Boolean.TRUE.equals(a.getPayoutsEnabled()),
					Boolean.TRUE.equals(a.getChargesEnabled()), bankName, last4);
		});
	}

	@Override
	public String createTransfer(long amount, String currency, String destinationAccountId, Map<String, String> metadata, String idempotencyKey) {
		TransferCreateParams.Builder params = TransferCreateParams.builder().setAmount(amount).setCurrency(currency.toLowerCase(Locale.ROOT))
			.setDestination(destinationAccountId);
		metadata.forEach(params::putMetadata);
		return call(() -> client.v1().transfers().create(params.build(), RequestOptions.builder().setIdempotencyKey(idempotencyKey).build()).getId());
	}

	static Intent intent(PaymentIntent pi) {
		String brand = null;
		String last4 = null;
		Charge charge = pi.getLatestChargeObject();
		if (charge != null && charge.getPaymentMethodDetails() != null && charge.getPaymentMethodDetails().getCard() != null) {
			brand = charge.getPaymentMethodDetails().getCard().getBrand();
			last4 = charge.getPaymentMethodDetails().getCard().getLast4();
		}
		String errorCode = null;
		String errorMessage = null;
		if (pi.getLastPaymentError() != null) {
			errorCode = pi.getLastPaymentError().getDeclineCode() != null ? pi.getLastPaymentError().getDeclineCode() : pi.getLastPaymentError().getCode();
			errorMessage = pi.getLastPaymentError().getMessage();
		}
		return new Intent(pi.getId(), pi.getStatus(), pi.getClientSecret(), pi.getAmount() == null ? 0 : pi.getAmount(),
				pi.getCurrency() == null ? null : pi.getCurrency().toUpperCase(Locale.ROOT), brand, last4, errorCode, errorMessage,
				pi.getMetadata() == null ? Map.of() : pi.getMetadata());
	}

	interface StripeCall<T> {

		T run() throws StripeException;

	}

	static <T> T call(StripeCall<T> call) {
		try {
			return call.run();
		}
		catch (ApiConnectionException | RateLimitException e) {
			throw new StripeFailure(e.getCode(), "stripe unavailable: " + e.getClass().getSimpleName(), true, e);
		}
		catch (StripeException e) {
			boolean serverSide = e.getStatusCode() != null && e.getStatusCode() >= 500;
			String code = e.getStripeError() != null && e.getStripeError().getCode() != null ? e.getStripeError().getCode() : e.getCode();
			String message = e.getStripeError() != null ? e.getStripeError().getMessage() : null;
			if (code == null && message != null && message.contains("signed up for Connect")) {
				code = "connect_not_enabled"; // the platform account has not activated Stripe Connect yet (dashboard -> Connect)
			}
			throw new StripeFailure(code, "stripe refused (" + e.getStatusCode() + " " + code + "): " + message, serverSide, e);
		}
	}

}
