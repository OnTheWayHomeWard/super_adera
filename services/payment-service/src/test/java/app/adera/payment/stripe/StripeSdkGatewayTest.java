package app.adera.payment.stripe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.stripe.StripeClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The real SDK adapter against a local stand-in for api.stripe.com: what we send, how answers and errors are read. */
class StripeSdkGatewayTest {

	record Seen(String method, String path, String body, String idempotencyKey, String auth, String contentType, String version) {
	}

	HttpServer server;
	List<Seen> seen = new ArrayList<>();
	int status = 200;
	String answer = "{}";
	StripeSdkGateway gateway;

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", ex -> {
			seen.add(new Seen(ex.getRequestMethod(), ex.getRequestURI().toString(), new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
					ex.getRequestHeaders().getFirst("Idempotency-Key"), ex.getRequestHeaders().getFirst("Authorization"),
						ex.getRequestHeaders().getFirst("Content-Type"), ex.getRequestHeaders().getFirst("Stripe-Version")));
			byte[] out = answer.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(status, out.length);
			ex.getResponseBody().write(out);
			ex.close();
		});
		server.start();
		gateway = new StripeSdkGateway(StripeClient.builder().setApiKey("sk_test_dummy").setMaxNetworkRetries(0)
			.setApiBase("http://127.0.0.1:" + server.getAddress().getPort()).build());
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	static String form(String body) {
		return URLDecoder.decode(body, StandardCharsets.UTF_8);
	}

	@Test
	void aPaymentIntentIsCreatedInTheCurrencyWithCardsAndAnIdempotencyKey() {
		answer = """
				{"id":"pi_123","object":"payment_intent","status":"requires_payment_method","client_secret":"pi_123_secret_abc","amount":1500,"currency":"usd",
				 "metadata":{"paymentId":"p-1"}}""";
		StripeGateway.Intent intent = gateway.createPaymentIntent(1500, "USD", "Adera payment o-1", Map.of("paymentId", "p-1"), "payment-p-1");
		assertThat(intent.id()).isEqualTo("pi_123");
		assertThat(intent.clientSecret()).isEqualTo("pi_123_secret_abc");
		assertThat(intent.currency()).isEqualTo("USD");
		Seen s = seen.get(0);
		assertThat(s.method()).isEqualTo("POST");
		assertThat(s.path()).isEqualTo("/v1/payment_intents");
		assertThat(s.idempotencyKey()).isEqualTo("payment-p-1");
		assertThat(s.auth()).isEqualTo("Bearer sk_test_dummy");
		assertThat(form(s.body())).contains("amount=1500", "currency=usd", "automatic_payment_methods[enabled]=true",
				"automatic_payment_methods[allow_redirects]=never", "metadata[paymentId]=p-1");
	}

	@Test
	void theCardAndTheDeclineAreReadFromTheIntent() {
		answer = """
				{"id":"pi_9","object":"payment_intent","status":"succeeded","amount":1000,"currency":"etb",
				 "latest_charge":{"id":"ch_1","object":"charge","payment_method_details":{"type":"card","card":{"brand":"visa","last4":"4242"}}}}""";
		StripeGateway.Intent ok = gateway.retrievePaymentIntent("pi_9");
		assertThat(ok.status()).isEqualTo("succeeded");
		assertThat(ok.cardBrand()).isEqualTo("visa");
		assertThat(ok.cardLast4()).isEqualTo("4242");
		assertThat(ok.chargeId()).isEqualTo("ch_1"); // the source_transaction of the partner's transfer
		assertThat(seen.get(0).path()).startsWith("/v1/payment_intents/pi_9").contains("expand");

		answer = """
				{"id":"pi_8","object":"payment_intent","status":"requires_payment_method","amount":1000,"currency":"usd",
				 "last_payment_error":{"type":"card_error","code":"card_declined","decline_code":"generic_decline","message":"Your card was declined."}}""";
		StripeGateway.Intent declined = gateway.retrievePaymentIntent("pi_8");
		assertThat(declined.errorCode()).isEqualTo("generic_decline");
		assertThat(declined.errorMessage()).isEqualTo("Your card was declined.");
	}

	@Test
	void errorsSayWhetherToRetry() {
		status = 400;
		answer = "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"amount_too_small\",\"message\":\"Amount must be at least $0.50 usd\"}}";
		assertThatThrownBy(() -> gateway.createPaymentIntent(10, "USD", null, Map.of(), "k")).isInstanceOf(StripeFailure.class)
			.satisfies(e -> {
				assertThat(((StripeFailure) e).code()).isEqualTo("amount_too_small");
				assertThat(((StripeFailure) e).temporary()).isFalse();
			});
		status = 500;
		answer = "{\"error\":{\"type\":\"api_error\",\"message\":\"boom\"}}";
		assertThatThrownBy(() -> gateway.retrievePaymentIntent("pi_1")).isInstanceOf(StripeFailure.class)
			.satisfies(e -> assertThat(((StripeFailure) e).temporary()).isTrue());
		server.stop(0);
		assertThatThrownBy(() -> gateway.retrievePaymentIntent("pi_1")).isInstanceOf(StripeFailure.class)
			.satisfies(e -> assertThat(((StripeFailure) e).temporary()).isTrue());
	}

	@Test
	void connectedAccountsUseAccountsV2() {
		answer = "{\"id\":\"acct_1\",\"object\":\"v2.core.account\"}";
		assertThat(gateway.createRecipientAccount(new StripeGateway.NewAccount("US", "owner@example.com", "Shop PLC", Map.of("partnerId", "p")),
				"payout-account-x")).isEqualTo("acct_1");
		Seen create = seen.get(0);
		assertThat(create.method()).isEqualTo("POST");
		assertThat(create.path()).isEqualTo("/v2/core/accounts");
		assertThat(create.contentType()).startsWith("application/json");
		assertThat(create.version()).isEqualTo(com.stripe.Stripe.API_VERSION);
		assertThat(create.idempotencyKey()).isEqualTo("payout-account-x");
		assertThat(create.body()).contains("\"contact_email\":\"owner@example.com\"", "\"display_name\":\"Shop PLC\"", "\"dashboard\":\"express\"",
				"\"identity\":{\"country\":\"us\"}", "\"fees_collector\":\"application\"", "\"losses_collector\":\"application\"",
				"\"stripe_transfers\":{\"requested\":true}", "\"include\":[\"configuration.recipient\"]", "\"partnerId\":\"p\"");

		answer = "{\"object\":\"v2.core.account_link\",\"url\":\"https://connect.stripe.com/d/setup/e/abc\",\"expires_at\":\"2026-12-17T11:00:00Z\"}";
		assertThat(gateway.createAccountLink("acct_1", "https://portal/return", "https://portal/refresh")).startsWith("https://connect.stripe.com/");
		assertThat(seen.get(1).path()).isEqualTo("/v2/core/account_links");
		assertThat(seen.get(1).body()).contains("\"account\":\"acct_1\"", "\"type\":\"account_onboarding\"", "\"fields\":\"eventually_due\"",
				"\"return_url\":\"https://portal/return\"", "\"refresh_url\":\"https://portal/refresh\"");

		answer = """
				{"id":"acct_1","object":"v2.core.account","configuration":{"recipient":{"capabilities":{"stripe_balance":{
				   "payouts":{"status":"restricted","status_details":[{"code":"requirements_past_due"}]},"stripe_transfers":{"status":"restricted"}}}}},
				 "requirements":{"entries":[{"awaiting_action_from":"user","description":"identity.entity_type"}]}}""";
		StripeGateway.Account onboarding = gateway.retrieveAccount("acct_1");
		assertThat(seen.get(2).method()).isEqualTo("GET");
		assertThat(seen.get(2).path()).startsWith("/v2/core/accounts/acct_1").contains("include=configuration.recipient");
		assertThat(onboarding.transfersActive()).isFalse();
		assertThat(onboarding.requirementsDue()).isTrue();
		answer = """
				{"id":"acct_1","object":"v2.core.account","configuration":{"recipient":{"capabilities":{"stripe_balance":{
				   "payouts":{"status":"active"},"stripe_transfers":{"status":"active","status_details":[]}}}}},"requirements":{"entries":[]}}""";
		StripeGateway.Account active = gateway.retrieveAccount("acct_1");
		assertThat(active.transfersActive()).isTrue();
		assertThat(active.payoutsActive()).isTrue();
		assertThat(active.requirementsDue()).isFalse();
	}

	@Test
	void aTransferNamesItsSourceChargeAndGroup() {
		answer = "{\"id\":\"tr_1\",\"object\":\"transfer\"}";
		assertThat(gateway.createTransfer(new StripeGateway.TransferRequest(9500, "USD", "acct_1", "ch_1", "pay-1", Map.of("paymentId", "pay-1"),
				"payout-pay-1"))).isEqualTo("tr_1");
		Seen s = seen.get(0);
		assertThat(s.path()).isEqualTo("/v1/transfers");
		assertThat(s.idempotencyKey()).isEqualTo("payout-pay-1");
		assertThat(form(s.body())).contains("amount=9500", "currency=usd", "destination=acct_1", "source_transaction=ch_1", "transfer_group=pay-1",
				"metadata[paymentId]=pay-1");
		// from the balance (a manual withdrawal): no source
		gateway.createTransfer(new StripeGateway.TransferRequest(2000, "USD", "acct_1", null, null, Map.of(), "withdrawal-w"));
		assertThat(form(seen.get(1).body())).doesNotContain("source_transaction", "transfer_group");
	}

	@Test
	void aRefusedTransferKeepsStripesMessage() {
		status = 400;
		answer = """
				{"error":{"type":"invalid_request_error","code":"insufficient_capabilities_for_transfer",
				 "message":"Your destination account needs to have the stripe_transfers capability enabled."}}""";
		assertThatThrownBy(() -> gateway.createTransfer(new StripeGateway.TransferRequest(100, "USD", "acct_1", "ch_1", null, Map.of(), "k")))
			.isInstanceOf(StripeFailure.class).satisfies(e -> {
				StripeFailure f = (StripeFailure) e;
				assertThat(f.code()).isEqualTo("insufficient_capabilities_for_transfer");
				assertThat(f.temporary()).isFalse();
				assertThat(f.providerMessage()).isEqualTo("Your destination account needs to have the stripe_transfers capability enabled.");
			});
		answer = "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"invalid_fields\",\"message\":\"identity.country is invalid\"}}";
		assertThatThrownBy(() -> gateway.createRecipientAccount(new StripeGateway.NewAccount("ET", null, null, Map.of()), "k2"))
			.isInstanceOf(StripeFailure.class).satisfies(e -> {
				assertThat(((StripeFailure) e).temporary()).isFalse();
				assertThat(((StripeFailure) e).providerMessage()).contains("identity.country is invalid");
			});
	}

}
