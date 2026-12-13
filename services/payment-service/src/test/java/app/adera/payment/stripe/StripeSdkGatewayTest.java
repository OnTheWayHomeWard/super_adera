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

	record Seen(String method, String path, String body, String idempotencyKey, String auth) {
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
					ex.getRequestHeaders().getFirst("Idempotency-Key"), ex.getRequestHeaders().getFirst("Authorization")));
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
	void connectAccountsLinksAndTransfers() {
		answer = "{\"id\":\"acct_1\",\"object\":\"account\"}";
		assertThat(gateway.createExpressAccount("US", Map.of("partnerId", "p"), "payout-account-x")).isEqualTo("acct_1");
		assertThat(form(seen.get(0).body())).contains("type=express", "country=US", "capabilities[transfers][requested]=true");
		answer = "{\"object\":\"account_link\",\"url\":\"https://connect.stripe.com/setup/e/acct_1/abc\"}";
		assertThat(gateway.createAccountLink("acct_1", "https://portal/return", "https://portal/refresh")).startsWith("https://connect.stripe.com/");
		assertThat(form(seen.get(1).body())).contains("type=account_onboarding", "return_url=https://portal/return");
		answer = """
				{"id":"acct_1","object":"account","details_submitted":true,"payouts_enabled":true,"charges_enabled":false,
				 "external_accounts":{"object":"list","data":[{"id":"ba_1","object":"bank_account","bank_name":"STRIPE TEST BANK","last4":"6789"}]}}""";
		StripeGateway.Account a = gateway.retrieveAccount("acct_1");
		assertThat(a.detailsSubmitted()).isTrue();
		assertThat(a.payoutsEnabled()).isTrue();
		assertThat(a.bankLast4()).isEqualTo("6789");
		answer = "{\"id\":\"tr_1\",\"object\":\"transfer\"}";
		assertThat(gateway.createTransfer(2000, "USD", "acct_1", Map.of("withdrawalId", "w"), "withdrawal-w")).isEqualTo("tr_1");
		assertThat(seen.get(3).idempotencyKey()).isEqualTo("withdrawal-w");
		assertThat(form(seen.get(3).body())).contains("amount=2000", "currency=usd", "destination=acct_1");
	}

}
