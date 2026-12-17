package app.adera.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import app.adera.payment.MoneyTestSupport;
import app.adera.payment.clients.NotificationClient;
import app.adera.payment.clients.RegistryClient;
import app.adera.payment.clients.UserDirectoryClient;
import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.ledger.AccountKind;
import app.adera.payment.stripe.FakeStripeGateway;
import app.adera.payment.stripe.StripeGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * The payment flow against Postgres and the fake Stripe provider: a signed mini app request (verification and response signing
 * are notification-service's, mocked here), the user's checkout and confirm, webhooks, expiry, the ledger and the callbacks.
 */
@SpringBootTest(properties = { "adera.payment.workers-enabled=false", "adera.payment.gateway-secret=" + MoneyTestSupport.GW,
		"adera.payment.dev-endpoints=true", "adera.payment.stripe-webhook-secret=whsec_test_local" })
class PaymentFlowTests extends MoneyTestSupport {

	static final String WEBHOOK_SECRET = "whsec_test_local";

	@MockitoBean NotificationClient notification;
	@MockitoBean RegistryClient registry;
	@MockitoBean UserDirectoryClient users;
	@Autowired StripeGateway stripe;
	@Autowired CallbackOutbox outbox;
	@Autowired PaymentJobs jobs;

	UUID appId;
	UUID userId;
	String alias;

	@BeforeEach
	void setUp() {
		auditWorks();
		appId = UUID.randomUUID();
		userId = UUID.randomUUID();
		alias = "u_p_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		partnerApp(List.of("pay.request"));
		app(List.of("USD", "ETB"), 100L, 500_000L);
		when(users.resolve(eq(appId), eq(alias))).thenReturn(Optional.of(userId));
		when(notification.signResponse(anyInt(), anyString(), any())).thenReturn(new NotificationClient.ResponseSignature("adera-sig-1", "1", "sig=="));
		when(notification.queueCallback(any(), any(), any(), any())).thenReturn(new NotificationClient.CallbackResult(true, null));
	}

	void partnerApp(List<String> capabilities) {
		org.mockito.Mockito.doReturn(new NotificationClient.Verdict(true, null, null, appId, "DEV", "ak_dev_1", "shop", capabilities)).when(notification)
			.verify(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
	}

	void app(List<String> currencies, Long min, Long max) {
		when(registry.app(eq(appId))).thenReturn(Optional.of(new RegistryClient.AppPaymentInfo(appId, "shop", "LIVE", Map.of("en", "Shop"),
				"https://cdn.example/logo.png", currencies, false, min, max)));
	}

	MockHttpServletRequestBuilder signed(MockHttpServletRequestBuilder b, String body) {
		return b.header("X-Adera-Key-Id", "ak_dev_1").header("X-Adera-Timestamp", String.valueOf(Instant.now().getEpochSecond()))
			.header("X-Adera-Signature", "partner-sig").header("X-Gateway-Secret", GW).header("X-Client-IP", "203.0.113.9")
			.contentType(MediaType.APPLICATION_JSON).content(body);
	}

	String createBody(long amount, String currency, String idem) {
		return "{\"amount\":" + amount + ",\"currency\":\"" + currency + "\",\"userAlias\":\"" + alias + "\",\"orderRef\":\"order-" + idem
				+ "\",\"description\":{\"en\":\"2 coffees\",\"am\":\"ሁለት ቡና\"},\"idempotencyKey\":\"" + idem + "\",\"metadata\":{\"table\":7}}";
	}

	ResultActions create(long amount, String currency, String idem) throws Exception {
		return mvc.perform(signed(post("/v1/payments"), createBody(amount, currency, idem)));
	}

	String newPayment(long amount, String currency) throws Exception {
		return body(create(amount, currency, "k-" + UUID.randomUUID()).andExpect(status().isCreated())).get("paymentId").asString();
	}

	MockHttpServletRequestBuilder asUser(MockHttpServletRequestBuilder b, UUID user) {
		return b.header("X-Gateway-Secret", GW).header("X-User-Id", user.toString()).contentType(MediaType.APPLICATION_JSON);
	}

	String checkout(String paymentId) throws Exception {
		JsonNode c = body(mvc.perform(asUser(post("/api/v1/payments/" + paymentId + "/checkout"), userId).content("{\"method\":\"card\"}"))
			.andExpect(status().isOk()));
		assertThat(c.get("provider").asString()).isEqualTo("stripe");
		assertThat(c.get("clientSecret").asString()).contains("_secret_");
		return c.get("paymentIntentId").asString();
	}

	void card(String intentId, String paymentMethod) throws Exception {
		mvc.perform(post("/dev/fake-stripe/payment-intents/" + intentId + "/confirm").contentType(MediaType.APPLICATION_JSON)
			.content("{\"paymentMethod\":\"" + paymentMethod + "\"}")).andExpect(status().isOk());
	}

	JsonNode confirm(String paymentId) throws Exception {
		return body(mvc.perform(asUser(post("/api/v1/payments/" + paymentId + "/confirm"), userId)).andExpect(status().isOk()));
	}

	ResultActions webhook(String payload, long ts, String secret) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
		return mvc.perform(post("/webhooks/stripe").header("Stripe-Signature", "t=" + ts + ",v1=" + sig).contentType(MediaType.APPLICATION_JSON).content(payload));
	}

	String event(String type, String objectId) {
		return "{\"id\":\"evt_" + UUID.randomUUID().toString().replace("-", "") + "\",\"object\":\"event\",\"type\":\"" + type
				+ "\",\"data\":{\"object\":{\"id\":\"" + objectId + "\",\"object\":\"payment_intent\"}}}";
	}

	// ---- creating (the mini app) -----------------------------------------------------------------------------------------

	@Test
	void aSignedRequestCreatesAPaymentAndTheAnswerIsSigned() throws Exception {
		JsonNode r = body(create(2_500, "USD", "k-1").andExpect(status().isCreated()).andExpect(header().string("X-Adera-Signature", "sig=="))
			.andExpect(header().string("X-Adera-Key-Id", "adera-sig-1")));
		assertThat(r.get("status").asString()).isEqualTo("CREATED");
		assertThat(r.get("amount").asLong()).isEqualTo(2_500);
		assertThat(r.get("currency").asString()).isEqualTo("USD");
		assertThat(Instant.parse(r.get("expiresAt").asString())).isAfter(Instant.now().plus(Duration.ofMinutes(25)));
		// what notification-service was asked to verify: our path, the hash of the exact body, the gateway's client address
		ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
		verify(notification).verify(eq("ak_dev_1"), anyString(), eq("partner-sig"), eq("POST"), eq("/v1/payments"), hash.capture(), eq("203.0.113.9"));
		assertThat(hash.getValue()).isEqualTo(java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256")
			.digest(createBody(2_500, "USD", "k-1").getBytes(StandardCharsets.UTF_8))));

		JsonNode again = body(create(2_500, "USD", "k-1").andExpect(status().isOk()));
		assertThat(again.get("paymentId").asString()).isEqualTo(r.get("paymentId").asString());
		assertThat(again.get("replayed").asBoolean()).isTrue();
		create(2_600, "USD", "k-1").andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("idempotency_key_reused"));

		JsonNode view = body(mvc.perform(signed(get("/v1/payments/" + r.get("paymentId").asString()), "")).andExpect(status().isOk()));
		assertThat(view.get("orderRef").asString()).isEqualTo("order-k-1");
		assertThat(view.get("metadata").get("table").asInt()).isEqualTo(7);
		assertThat(view.has("userId")).isFalse();
	}

	@Test
	void everythingTheContractListsIsValidated() throws Exception {
		mvc.perform(signed(post("/v1/payments"), "{\"amount\":1.5,\"currency\":\"usd\",\"userAlias\":\"bob\",\"idempotencyKey\":\"has space\",\"x\":1}"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("validation_failed"))
			.andExpect(jsonPath("$.fields.amount").exists()).andExpect(jsonPath("$.fields.currency").exists()).andExpect(jsonPath("$.fields.userAlias").exists())
			.andExpect(jsonPath("$.fields.orderRef").exists()).andExpect(jsonPath("$.fields.idempotencyKey").exists()).andExpect(jsonPath("$.fields.x").exists());
		mvc.perform(signed(post("/v1/payments"), createBody(1000, "USD", "m").replace("{\"table\":7}", "{\"big\":\"" + "x".repeat(2100) + "\"}")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.metadata").exists());

		app(List.of("ETB"), 100L, 500_000L);
		create(1_000, "USD", "c1").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("currency_not_allowed"))
			.andExpect(jsonPath("$.fields.currency").value("allowed: ETB"));
		app(List.of("USD", "ETB"), 100L, 500_000L);
		create(500_001, "ETB", "c2").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("amount_above_maximum"))
			.andExpect(jsonPath("$.maximum").value(500_000));
		create(99, "ETB", "c3").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("amount_below_minimum"));
		app(List.of("USD"), null, null);
		create(49, "USD", "c4").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("amount_below_minimum")); // Stripe's card minimum

		when(users.resolve(eq(appId), eq(alias))).thenReturn(Optional.empty());
		create(1_000, "USD", "c5").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.error").value("user_unreachable"));

		partnerApp(List.of("notify.sms"));
		create(1_000, "USD", "c6").andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("capability_not_granted"));
	}

	@Test
	void signatureProblemsAndSwitchesAreRefusedAndStillSigned() throws Exception {
		when(notification.verify(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
			.thenReturn(new NotificationClient.Verdict(false, 401, "invalid_signature", null, null, null, null, null));
		create(1_000, "USD", "s1").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("invalid_signature"))
			.andExpect(header().string("X-Adera-Signature", "sig=="));
		mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error").value("missing_signature"));
		when(notification.verify(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
			.thenThrow(new UpstreamUnavailableException("down", null));
		create(1_000, "USD", "s2").andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error").value("service_unavailable"));
		partnerApp(List.of("pay.request"));
		mvc.perform(signed(post("/v1/payments"), "x".repeat(70_000))).andExpect(status().isPayloadTooLarge());

		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "SUPER_ADMIN").content("{\"paymentsKillAll\":true}")).andExpect(status().isOk());
		try {
			create(1_000, "USD", "s3").andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error").value("payments_disabled"));
		}
		finally {
			mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "SUPER_ADMIN").content("{\"paymentsKillAll\":false}")).andExpect(status().isOk());
		}
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"stripeEnabled\":false}")).andExpect(status().isOk());
		try {
			create(1_000, "USD", "s4").andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("provider_disabled"));
		}
		finally {
			mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"stripeEnabled\":true}")).andExpect(status().isOk());
		}
	}

	// ---- per-app fee -----------------------------------------------------------------------------------------------------

	String paidPayment(long amount, String currency) throws Exception {
		String paymentId = newPayment(amount, currency);
		card(checkout(paymentId), "pm_card_visa");
		assertThat(confirm(paymentId).get("status").asString()).isEqualTo("SUCCEEDED");
		return paymentId;
	}

	JsonNode staffPayment(String paymentId) throws Exception {
		return body(mvc.perform(asStaff(get("/admin/api/v1/payments/" + paymentId), "VIEWER")).andExpect(status().isOk()));
	}

	@Test
	void anAppsOwnFeeIsUsedForNewPaymentsFrozenOnThemAndClearedBackToTheGeneralFee() throws Exception {
		int general = body(mvc.perform(asStaff(get("/admin/api/v1/payment-settings"), "VIEWER"))).get("feeBps").get("USD").get("card").asInt();
		String base = "/admin/api/v1/money/apps/" + appId;
		JsonNode none = body(mvc.perform(asStaff(get(base), "VIEWER")).andExpect(status().isOk()));
		assertThat(none.get("fees").get("overrides").isEmpty()).isTrue();
		assertThat(none.get("fees").get("effective").get("USD").get("card").asInt()).isEqualTo(general);
		assertThat(none.get("counts").get("payments").asLong()).isZero();

		// roles and validation
		mvc.perform(asStaff(put(base + "/fees"), "VIEWER").content("{\"feeBps\":{\"USD\":{\"card\":450}}}")).andExpect(status().isForbidden());
		mvc.perform(asStaff(delete(base + "/fees/USD/card"), "VIEWER")).andExpect(status().isForbidden());
		for (String bad : List.of("{\"feeBps\":{\"USD\":{\"card\":5001}}}", "{\"feeBps\":{\"USD\":{\"card\":-1}}}", "{\"feeBps\":{\"GBP\":{\"card\":100}}}",
				"{\"feeBps\":{\"USD\":{\"paypal\":100}}}", "{\"feeBps\":{\"USD\":{\"card\":4.5}}}", "{\"feeBps\":{}}", "{}", "{\"feeBps\":{\"USD\":{\"card\":450}},\"x\":1}")) {
			mvc.perform(asStaff(put(base + "/fees"), "ADMIN").content(bad)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("validation_failed"));
		}
		mvc.perform(asStaff(delete(base + "/fees/GBP/card"), "ADMIN")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.currency").exists());
		mvc.perform(asStaff(delete(base + "/fees/USD/paypal"), "ADMIN")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.method").exists());
		verify(audit, never()).record(any(), any(), eq("payment_fee.app_set"), any(), any(), any(), any());

		// 4.5% for this app, USD only
		JsonNode set = body(mvc.perform(asStaff(put(base + "/fees"), "ADMIN").content("{\"feeBps\":{\"USD\":{\"card\":450}}}")).andExpect(status().isOk()));
		assertThat(set.get("fees").get("overrides").get("USD").get("card").asInt()).isEqualTo(450);
		assertThat(set.get("fees").get("effective").get("USD").get("card").asInt()).isEqualTo(450);
		assertThat(set.get("fees").get("general").get("USD").get("card").asInt()).isEqualTo(general);
		assertThat(set.get("fees").get("overrides").has("ETB")).isFalse();
		verify(audit).record(eq(staffId.toString()), eq("ADMIN"), eq("payment_fee.app_set"), eq("mini_app"), eq(appId.toString()), any(), any());
		JsonNode list = body(mvc.perform(asStaff(get("/admin/api/v1/money/app-fees"), "VIEWER")).andExpect(status().isOk()));
		assertThat(list.get("items").toString()).contains(appId.toString());

		String first = paidPayment(10_000, "USD");
		assertThat(staffPayment(first).get("feeBps").asInt()).isEqualTo(450);
		assertThat(staffPayment(first).get("fee").asLong()).isEqualTo(450);
		assertThat(staffPayment(first).get("net").asLong()).isEqualTo(9_550);
		// ETB has no own fee: the general one
		String etb = newPayment(10_000, "ETB");
		assertThat(staffPayment(etb).get("feeBps").asInt()).isEqualTo(body(mvc.perform(asStaff(get("/admin/api/v1/payment-settings"), "VIEWER"))).get("feeBps")
			.get("ETB").get("card").asInt());

		// a later change does not touch a payment already created
		String created = newPayment(10_000, "USD");
		mvc.perform(asStaff(put(base + "/fees"), "ADMIN").content("{\"feeBps\":{\"USD\":{\"card\":300}}}")).andExpect(status().isOk());
		card(checkout(created), "pm_card_visa");
		confirm(created);
		assertThat(staffPayment(created).get("fee").asLong()).isEqualTo(450);
		assertThat(staffPayment(first).get("fee").asLong()).isEqualTo(450);

		// the partner sees the effective fee
		Member owner = member(UUID.randomUUID(), true, "VERIFIED", appId, "OWNER");
		JsonNode summary = body(mvc.perform(asPartner(get("/partner/api/v1/money/summary"), owner)).andExpect(status().isOk()));
		assertThat(summary.get("fees").get(appId.toString()).get("USD").get("card").asInt()).isEqualTo(300);
		for (JsonNode row : summary.get("apps")) {
			if ("USD".equals(row.get("currency").asString())) {
				assertThat(row.get("feeBps").asInt()).isEqualTo(300);
			}
		}

		// the app's money in the backoffice
		JsonNode money = body(mvc.perform(asStaff(get(base), "VIEWER")).andExpect(status().isOk()));
		assertThat(money.get("counts").get("payments").asLong()).isEqualTo(3);
		assertThat(money.get("counts").get("succeeded").asLong()).isEqualTo(2);
		JsonNode usd = null;
		for (JsonNode b : money.get("balances")) {
			if ("USD".equals(b.get("currency").asString())) {
				usd = b;
			}
		}
		assertThat(usd).isNotNull();
		assertThat(usd.get("lifetimeGross").asLong()).isEqualTo(20_000);
		assertThat(usd.get("lifetimeFees").asLong()).isEqualTo(900);
		assertThat(usd.get("pending").asLong()).isEqualTo(19_100);
		assertThat(body(mvc.perform(asStaff(get("/admin/api/v1/payments?appId=" + appId), "VIEWER"))).get("items").size()).isEqualTo(3);
		assertThat(body(mvc.perform(asStaff(get("/admin/api/v1/payments?appId=" + UUID.randomUUID()), "VIEWER"))).get("items").size()).isZero();
		mvc.perform(asStaff(get("/admin/api/v1/withdrawals?appId=" + appId), "VIEWER")).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

		// back to the general fee
		JsonNode cleared = body(mvc.perform(asStaff(delete(base + "/fees/USD/card"), "ADMIN")).andExpect(status().isOk()));
		assertThat(cleared.get("fees").get("overrides").isEmpty()).isTrue();
		assertThat(cleared.get("fees").get("effective").get("USD").get("card").asInt()).isEqualTo(general);
		verify(audit).record(eq(staffId.toString()), eq("ADMIN"), eq("payment_fee.app_clear"), eq("mini_app"), eq(appId.toString()), any(), any());
		mvc.perform(asStaff(delete(base + "/fees/USD/card"), "ADMIN")).andExpect(status().isOk()); // nothing left: fine, not audited again
		verify(audit).record(any(), any(), eq("payment_fee.app_clear"), any(), any(), any(), any());
		assertThat(staffPayment(newPayment(10_000, "USD")).get("feeBps").asInt()).isEqualTo(general);
		assertThat(body(mvc.perform(asStaff(get("/admin/api/v1/money/app-fees"), "VIEWER"))).get("items").toString()).doesNotContain(appId.toString());
	}

	@Test
	void anAuditFailureUndoesAnAppFeeChange() throws Exception {
		auditDown();
		try {
			mvc.perform(asStaff(put("/admin/api/v1/money/apps/" + appId + "/fees"), "ADMIN").content("{\"feeBps\":{\"USD\":{\"card\":450}}}"))
				.andExpect(status().is(503));
		}
		finally {
			auditWorks();
		}
		assertThat(body(mvc.perform(asStaff(get("/admin/api/v1/money/apps/" + appId), "VIEWER"))).get("fees").get("overrides").isEmpty()).isTrue();
	}

	// ---- paying (the super app user) -------------------------------------------------------------------------------------

	@Test
	void aCardPaymentSucceedsIsRecordedInTheLedgerAndReportedToTheApp() throws Exception {
		String paymentId = newPayment(10_000, "USD");
		JsonNode shown = body(mvc.perform(asUser(get("/api/v1/payments/" + paymentId), userId)).andExpect(status().isOk()));
		assertThat(shown.get("app").get("name").asString()).isEqualTo("Shop");
		assertThat(shown.get("app").get("logoUrl").asString()).isEqualTo("https://cdn.example/logo.png");
		assertThat(shown.get("description").get("en").asString()).isEqualTo("2 coffees");
		assertThat(shown.get("methods").get(0).get("key").asString()).isEqualTo("card");
		// nobody else can see or pay it
		mvc.perform(asUser(get("/api/v1/payments/" + paymentId), UUID.randomUUID())).andExpect(status().isNotFound());
		mvc.perform(asUser(post("/api/v1/payments/" + paymentId + "/checkout"), UUID.randomUUID()).content("{}")).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/payments/" + paymentId).header("X-User-Id", userId.toString())).andExpect(status().isUnauthorized());

		String intent = checkout(paymentId);
		assertThat(checkout(paymentId)).isEqualTo(intent); // opening it again: the same intent
		card(intent, "pm_card_visa");
		JsonNode confirmed = confirm(paymentId);
		assertThat(confirmed.get("status").asString()).isEqualTo("SUCCEEDED");
		assertThat(confirmed.get("cardLast4").asString()).isEqualTo("4242");
		assertThat(confirm(paymentId).get("status").asString()).isEqualTo("SUCCEEDED"); // idempotent

		Map<AccountKind, Long> b = ledger.balances(appId, "USD");
		assertThat(b.get(AccountKind.APP_PENDING)).isEqualTo(9_500);
		assertThat(jdbc.sql("SELECT count(*) FROM ledger_journal WHERE payment_id = CAST(:p AS uuid)").param("p", paymentId).query(Long.class).single())
			.isEqualTo(1);
		JsonNode view = body(mvc.perform(signed(get("/v1/payments/" + paymentId), "")));
		assertThat(view.get("fee").asLong()).isEqualTo(500);
		assertThat(view.get("net").asLong()).isEqualTo(9_500);
		assertThat(Duration.between(Instant.parse(view.get("paidAt").asString()), Instant.parse(view.get("availableAt").asString()))).isEqualTo(Duration.ofDays(7));

		assertThat(outbox.runOnce()).isGreaterThanOrEqualTo(1);
		@SuppressWarnings("unchecked")
		ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
		verify(notification).queueCallback(any(UUID.class), eq(appId), eq("payment.succeeded"), data.capture());
		assertThat(data.getValue()).containsEntry("paymentId", paymentId).containsEntry("orderRef", data.getValue().get("orderRef"))
			.containsEntry("status", "SUCCEEDED").containsEntry("currency", "USD").containsKey("at");
		assertThat(((Number) data.getValue().get("amount")).longValue()).isEqualTo(10_000);
		assertThat(jdbc.sql("SELECT status FROM callback_outbox WHERE payment_id = CAST(:p AS uuid)").param("p", paymentId).query(String.class).single())
			.isEqualTo("SENT");
		mvc.perform(asUser(post("/api/v1/payments/" + paymentId + "/checkout"), userId).content("{}")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("payment_not_open"));
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void aDeclinedCardFailsThePaymentWhenTheSheetClosesAndTheAppIsTold() throws Exception {
		String paymentId = newPayment(5_000, "ETB");
		String intent = checkout(paymentId);
		card(intent, "4000000000000002");
		// the webhook arrives while the user may still try another card: not failed yet
		webhook(event("payment_intent.payment_failed", intent), Instant.now().getEpochSecond(), WEBHOOK_SECRET).andExpect(status().isOk());
		assertThat(body(mvc.perform(asUser(get("/api/v1/payments/" + paymentId), userId))).get("status").asString()).isEqualTo("CREATED");
		JsonNode confirmed = confirm(paymentId);
		assertThat(confirmed.get("status").asString()).isEqualTo("FAILED");
		assertThat(confirmed.get("failureCode").asString()).isEqualTo("generic_decline");
		assertThat(stripe.retrievePaymentIntent(intent).status()).isEqualTo("canceled"); // cannot succeed later by itself
		outbox.runOnce();
		verify(notification).queueCallback(any(UUID.class), eq(appId), eq("payment.failed"), any());
		assertThat(ledger.balances(appId, "ETB").get(AccountKind.APP_PENDING)).isZero();
	}

	@Test
	void threeDSecureWaitsForTheUserThenAWebhookCompletesIt() throws Exception {
		String paymentId = newPayment(3_000, "USD");
		String intent = checkout(paymentId);
		card(intent, "4000002500003155");
		assertThat(confirm(paymentId).get("status").asString()).isEqualTo("REQUIRES_ACTION");
		((FakeStripeGateway) stripe).authenticate(intent, true);
		String evt = event("payment_intent.succeeded", intent);
		webhook(evt, Instant.now().getEpochSecond(), WEBHOOK_SECRET).andExpect(status().isOk()).andExpect(jsonPath("$.received").value(true));
		webhook(evt, Instant.now().getEpochSecond(), WEBHOOK_SECRET).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));
		assertThat(body(mvc.perform(signed(get("/v1/payments/" + paymentId), ""))).get("status").asString()).isEqualTo("SUCCEEDED");
		assertThat(ledger.balances(appId, "USD").get(AccountKind.APP_PENDING)).isEqualTo(2_850);
	}

	@Test
	void webhooksMustCarryStripesSignature() throws Exception {
		String payload = event("payment_intent.succeeded", "pi_x");
		webhook(payload, Instant.now().getEpochSecond(), "whsec_wrong").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_signature"));
		webhook(payload, Instant.now().minusSeconds(3600).getEpochSecond(), WEBHOOK_SECRET).andExpect(status().isBadRequest());
		mvc.perform(post("/webhooks/stripe").contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("missing_signature"));
		webhook(payload, Instant.now().getEpochSecond(), WEBHOOK_SECRET).andExpect(status().isOk()); // unknown intent: accepted, nothing to do
	}

	@Test
	void anUnpaidPaymentExpiresAndTheAppIsTold() throws Exception {
		String paymentId = newPayment(2_000, "USD");
		String intent = checkout(paymentId);
		jdbc.sql("UPDATE payment SET expires_at = now() - interval '1 minute' WHERE id = CAST(:p AS uuid)").param("p", paymentId).update();
		assertThat(jobs.expireDue()).isGreaterThanOrEqualTo(1);
		assertThat(body(mvc.perform(signed(get("/v1/payments/" + paymentId), ""))).get("status").asString()).isEqualTo("EXPIRED");
		assertThat(stripe.retrievePaymentIntent(intent).status()).isEqualTo("canceled");
		outbox.runOnce();
		verify(notification).queueCallback(any(UUID.class), eq(appId), eq("payment.failed"), any());
		mvc.perform(asUser(post("/api/v1/payments/" + paymentId + "/checkout"), userId).content("{}")).andExpect(status().isConflict());
	}

	@Test
	void aCallbackHandOverIsRetriedWhileNotificationServiceIsAway() throws Exception {
		String paymentId = newPayment(1_000, "USD");
		card(checkout(paymentId), "pm_card_visa");
		confirm(paymentId);
		when(notification.queueCallback(any(), any(), any(), any())).thenThrow(new UpstreamUnavailableException("down", null));
		outbox.runOnce();
		String state = jdbc.sql("SELECT status || ':' || attempts FROM callback_outbox WHERE payment_id = CAST(:p AS uuid)").param("p", paymentId)
			.query(String.class).single();
		assertThat(state).isEqualTo("PENDING:1");
		outbox.runOnce(); // not before its time
		assertThat(jdbc.sql("SELECT attempts FROM callback_outbox WHERE payment_id = CAST(:p AS uuid)").param("p", paymentId).query(Integer.class).single())
			.isEqualTo(1);
		verify(notification, never()).queueCallback(any(), any(), eq("payment.failed"), any());
	}

	@Test
	void stripeMoneyAlwaysWinsOverExpiry() throws Exception {
		String paymentId = newPayment(4_000, "USD");
		String intent = checkout(paymentId);
		card(intent, "pm_card_visa"); // paid, but the phone never called confirm and no webhook came
		jdbc.sql("UPDATE payment SET expires_at = now() - interval '1 minute' WHERE id = CAST(:p AS uuid)").param("p", paymentId).update();
		jobs.expireDue();
		assertThat(body(mvc.perform(signed(get("/v1/payments/" + paymentId), ""))).get("status").asString()).isEqualTo("SUCCEEDED");
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void aConfirmedCardPaymentIsTransferredToThePartnersStripeAccountRightAway() throws Exception {
		UUID partnerId = UUID.randomUUID();
		when(partnerAccess.appPartner(eq(appId))).thenReturn(Optional.of(new app.adera.payment.clients.PartnerAccessClient.AppPartner(appId, partnerId,
				"ACTIVE", "VERIFIED")));
		String acct = stripe.createRecipientAccount(new StripeGateway.NewAccount("US", "o@example.com", "Shop", Map.of()), "flow-" + partnerId);
		((FakeStripeGateway) stripe).setTransfersActive(acct, true);
		jdbc.sql("""
				INSERT INTO payout_account (id, partner_id, currency, kind, stripe_account_id, stripe_transfers_status, status, usable_from, is_default,
				  decided_at, created_at, updated_at)
				VALUES (:id, :p, 'USD', 'STRIPE', :s, 'active', 'APPROVED', now(), TRUE, now(), now(), now())""")
			.param("id", UUID.randomUUID()).param("p", partnerId).param("s", acct).update();

		String paymentId = newPayment(10_000, "USD");
		String intent = checkout(paymentId);
		card(intent, "pm_card_visa");
		assertThat(confirm(paymentId).get("status").asString()).isEqualTo("SUCCEEDED");

		var w = jdbc.sql("SELECT status, reference, amount FROM withdrawal WHERE payment_id = CAST(:p AS uuid) AND kind = 'AUTO'").param("p", paymentId)
			.query().singleRow();
		assertThat(w.get("status")).isEqualTo("PAID");
		Map<String, Object> transfer = ((FakeStripeGateway) stripe).transfer((String) w.get("reference"));
		assertThat(transfer).containsEntry("destination", acct).containsEntry("transferGroup", paymentId)
			.containsEntry("sourceTransaction", stripe.retrievePaymentIntent(intent).chargeId());
		assertThat((String) transfer.get("sourceTransaction")).startsWith("ch_fake_");
		assertThat(ledger.balances(appId, "USD").get(AccountKind.APP_PAID_OUT)).isEqualTo(9_500);
		// the mini app's callback still says net 9 500; nothing about the partner's payout leaks into it
		assertThat(body(mvc.perform(signed(get("/v1/payments/" + paymentId), ""))).get("net").asLong()).isEqualTo(9_500);
		assertThat(ledger.check()).isEmpty();
	}

}
