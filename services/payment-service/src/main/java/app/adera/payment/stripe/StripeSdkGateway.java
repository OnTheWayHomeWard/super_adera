package app.adera.payment.stripe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.stripe.StripeClient;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.RateLimitException;
import com.stripe.exception.StripeException;
import com.stripe.model.Charge;
import com.stripe.model.PaymentIntent;
import com.stripe.net.ApiResource;
import com.stripe.net.RawRequestOptions;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.TransferCreateParams;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The real Stripe API through the official SDK (stripe-java). The secret key never leaves this object. Connected accounts use
 * Accounts v2 (/v2/core/accounts, /v2/core/account_links; the legacy v1 "type: express" create is refused on Adera's platform), sent
 * through the same client (raw JSON requests: same key, Stripe-Version, timeouts, network retries and error mapping as the v1 calls).
 */
public class StripeSdkGateway implements StripeGateway {

	private static final JsonMapper JSON = JsonMapper.builder().build();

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
	public String createRecipientAccount(NewAccount account, String idempotencyKey) {
		Map<String, Object> body = new LinkedHashMap<>();
		if (account.email() != null && !account.email().isBlank()) {
			body.put("contact_email", account.email());
		}
		if (account.displayName() != null && !account.displayName().isBlank()) {
			body.put("display_name", account.displayName());
		}
		body.put("dashboard", "express");
		body.put("identity", Map.of("country", account.country().toLowerCase(Locale.ROOT)));
		body.put("defaults", Map.of("responsibilities", Map.of("fees_collector", "application", "losses_collector", "application")));
		body.put("configuration", Map.of("recipient", Map.of("capabilities", Map.of("stripe_balance", Map.of("stripe_transfers", Map.of("requested", true))))));
		if (account.metadata() != null && !account.metadata().isEmpty()) {
			body.put("metadata", account.metadata());
		}
		body.put("include", List.of("configuration.recipient"));
		return call(() -> v2(ApiResource.RequestMethod.POST, "/v2/core/accounts", body, idempotencyKey).path("id").asString());
	}

	@Override
	public String createAccountLink(String accountId, String returnUrl, String refreshUrl) {
		Map<String, Object> onboarding = new LinkedHashMap<>();
		onboarding.put("collection_options", Map.of("fields", "eventually_due"));
		onboarding.put("return_url", returnUrl);
		onboarding.put("refresh_url", refreshUrl);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("account", accountId);
		body.put("use_case", Map.of("type", "account_onboarding", "account_onboarding", onboarding));
		return call(() -> v2(ApiResource.RequestMethod.POST, "/v2/core/account_links", body, null).path("url").asString());
	}

	@Override
	public Account retrieveAccount(String accountId) {
		return call(() -> account(v2(ApiResource.RequestMethod.GET,
				"/v2/core/accounts/" + accountId + "?include=configuration.recipient&include=requirements", null, null)));
	}

	/** Reads an Accounts v2 answer: the recipient capabilities' statuses, and whether Stripe still waits for the partner. */
	static Account account(JsonNode a) {
		JsonNode balance = a.path("configuration").path("recipient").path("capabilities").path("stripe_balance");
		boolean due = false;
		for (JsonNode e : a.path("requirements").path("entries")) {
			if ("user".equals(e.path("awaiting_action_from").asString(null))) {
				due = true;
			}
		}
		return new Account(a.path("id").asString(null), balance.path("stripe_transfers").path("status").asString(null),
				balance.path("payouts").path("status").asString(null), due);
	}

	@Override
	public String createTransfer(TransferRequest t) {
		TransferCreateParams.Builder params = TransferCreateParams.builder().setAmount(t.amount()).setCurrency(t.currency().toLowerCase(Locale.ROOT))
			.setDestination(t.destination());
		if (t.sourceTransaction() != null) {
			params.setSourceTransaction(t.sourceTransaction());
		}
		if (t.transferGroup() != null) {
			params.setTransferGroup(t.transferGroup());
		}
		if (t.metadata() != null) {
			t.metadata().forEach(params::putMetadata);
		}
		return call(() -> client.v1().transfers().create(params.build(), RequestOptions.builder().setIdempotencyKey(t.idempotencyKey()).build()).getId());
	}

	@Override
	public String findTransfer(String transferGroup, String destination) {
		return call(() -> {
			var page = client.v1().transfers().list(com.stripe.param.TransferListParams.builder().setTransferGroup(transferGroup).setDestination(destination)
				.setLimit(1L).build());
			return page.getData() == null || page.getData().isEmpty() ? null : page.getData().get(0).getId();
		});
	}

	/** A v2 request (JSON) through the SDK's client: same key, Stripe-Version, timeouts, retries and errors as the v1 calls. */
	private JsonNode v2(ApiResource.RequestMethod method, String path, Map<String, Object> body, String idempotencyKey) throws StripeException {
		RawRequestOptions.RawRequestOptionsBuilder options = RawRequestOptions.builder();
		if (idempotencyKey != null) {
			options.setIdempotencyKey(idempotencyKey);
		}
		String answer = client.rawRequest(method, path, body == null ? null : JSON.writeValueAsString(body), options.build()).body();
		return JSON.readTree(answer);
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
				pi.getMetadata() == null ? Map.of() : pi.getMetadata(), pi.getLatestCharge());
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
			String message = e.getStripeError() != null && e.getStripeError().getMessage() != null ? e.getStripeError().getMessage() : e.getMessage();
			if (code == null && message != null && message.contains("signed up for Connect")) {
				code = "connect_not_enabled"; // the platform account has not activated Stripe Connect yet (dashboard -> Connect)
			}
			throw new StripeFailure(code, "stripe refused (" + e.getStatusCode() + " " + code + "): " + message, serverSide, e, message);
		}
	}

}
