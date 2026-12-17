package app.adera.payment.payout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.payment.MoneyTestSupport;
import app.adera.payment.clients.PartnerAccessClient;
import app.adera.payment.ledger.AccountKind;
import app.adera.payment.stripe.FakeStripeGateway;
import app.adera.payment.stripe.StripeFailure;
import app.adera.payment.stripe.StripeGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * Automatic settlement against Postgres with the fake Stripe provider: a USD payment's net is transferred to the partner's Stripe
 * account at once (source charge, transfer group, idempotency key from the payment), exactly once; refusals put the money back and
 * are retried (job and staff); an unreachable Stripe keeps it reserved; the balance is swept out once an account is approved; ETB
 * goes through the placeholder local provider (staff pay by hand); the per-currency switch and KYC stop it.
 */
@SpringBootTest(properties = { "adera.payment.workers-enabled=false", "adera.payment.gateway-secret=" + MoneyTestSupport.GW })
class AutoPayoutTests extends MoneyTestSupport {

	@Autowired AutoPayoutService payouts;
	@Autowired StripeGateway stripe;

	UUID partnerId;
	UUID app;
	Member owner;

	FakeStripeGateway fake() {
		return (FakeStripeGateway) stripe;
	}

	@BeforeEach
	void setUp() {
		auditWorks();
		partnerId = UUID.randomUUID();
		app = UUID.randomUUID();
		owner = member(partnerId, true, "VERIFIED", app, "OWNER");
		payable("VERIFIED");
		fake().failNextTransfers(0, null);
	}

	@AfterEach
	void switchesBackOn() throws Exception {
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"autoPayout\":{\"USD\":true,\"ETB\":true}}")).andExpect(status().isOk());
	}

	void payable(String kyc) {
		when(partnerAccess.appPartner(eq(app))).thenReturn(Optional.of(new PartnerAccessClient.AppPartner(app, partnerId, "ACTIVE", kyc)));
	}

	JsonNode partner(MockHttpServletRequestBuilder b, int expected) throws Exception {
		return body(mvc.perform(asPartner(b, owner)).andExpect(status().is(expected)));
	}

	/** The owner onboards with Stripe (the fake counts the account as verified once the link was made): APPROVED at once. */
	String stripeAccount() throws Exception {
		JsonNode o = partner(post("/partner/api/v1/money/payout-accounts/stripe").content("{\"currency\":\"USD\"}"), 201);
		assertThat(o.get("payoutAccount").get("status").asString()).isEqualTo("APPROVED");
		return o.get("payoutAccount").get("stripe").get("accountId").asString();
	}

	/** A USD payment that just succeeded, with its charge, as the payment flow records it. */
	UUID paid(String currency, long amount) {
		UUID id = succeededPayment(app, currency, amount, Instant.now(), Instant.now().plus(Duration.ofDays(7)));
		jdbc.sql("UPDATE payment SET provider_charge_id = :c WHERE id = :id").param("c", "ch_fake_" + id.toString().substring(0, 8)).param("id", id).update();
		return id;
	}

	Map<String, Object> payout(UUID paymentId) {
		return jdbc.sql("SELECT * FROM withdrawal WHERE payment_id = :p AND kind = 'AUTO' AND status <> 'CANCELLED'").param("p", paymentId).query().singleRow();
	}

	void dueNow(Object payoutId) {
		jdbc.sql("UPDATE withdrawal SET next_attempt_at = now() - interval '1 second' WHERE id = :id").param("id", payoutId).update();
	}

	@Test
	void aUsdPaymentIsTransferredToTheConnectedAccountAtOnceAndOnlyOnce() throws Exception {
		String acct = stripeAccount();
		UUID p = paid("USD", 10_000); // fee 500, net 9 500
		payouts.onPaymentSucceeded(p);
		payouts.onPaymentSucceeded(p); // a webhook and confirm both say "succeeded"
		assertThat(payouts.sweep(null)).isZero();

		Map<String, Object> w = payout(p);
		assertThat(w.get("status")).isEqualTo("PAID");
		assertThat(w.get("provider")).isEqualTo("stripe");
		assertThat(((Number) w.get("amount")).longValue()).isEqualTo(9_500);
		String transfer = (String) w.get("reference");
		assertThat(transfer).startsWith("tr_fake_");
		Map<String, Object> t = fake().transfer(transfer);
		assertThat(t).containsEntry("destination", acct).containsEntry("sourceTransaction", "ch_fake_" + p.toString().substring(0, 8))
			.containsEntry("transferGroup", p.toString()).containsEntry("idempotencyKey", "payout-" + p).containsEntry("amount", 9_500L);
		assertThat(fake().transfers().values().stream().filter(x -> p.toString().equals(x.get("transferGroup")))).hasSize(1);

		Map<AccountKind, Long> b = ledger.balances(app, "USD");
		assertThat(b.get(AccountKind.APP_PENDING)).isZero(); // no holding period
		assertThat(b.get(AccountKind.APP_AVAILABLE)).isZero();
		assertThat(b.get(AccountKind.APP_RESERVED)).isZero();
		assertThat(b.get(AccountKind.APP_PAID_OUT)).isEqualTo(9_500);
		assertThat(ledger.check()).isEmpty();

		JsonNode tx = partner(get("/partner/api/v1/money/transactions/" + p), 200);
		assertThat(tx.get("payoutStatus").asString()).isEqualTo("PAID");
		assertThat(tx.get("payout").get("transferred").asBoolean()).isTrue();
		assertThat(tx.get("payout").get("reference").asString()).isEqualTo(transfer);
		JsonNode list = body(mvc.perform(asStaff(get("/admin/api/v1/withdrawals?kind=AUTO&appId=" + app), "VIEWER")).andExpect(status().isOk()));
		assertThat(list.get("items")).hasSize(1);
		assertThat(list.get("items").get(0).get("kind").asString()).isEqualTo("AUTO");
		assertThat(list.get("items").get(0).get("transferred").asBoolean()).isTrue();
		assertThat(list.get("items").get(0).get("paymentId").asString()).isEqualTo(p.toString());
		JsonNode mine = partner(get("/partner/api/v1/money/withdrawals?appId=" + app), 200);
		assertThat(mine.get("items").get(0).get("reference").asString()).isEqualTo(transfer);
	}

	@Test
	void aRefusedTransferPutsTheMoneyBackIsRetriedAndStaffCanRetryAtOnce() throws Exception {
		String acct = stripeAccount();
		fake().failNextTransfers(1, new StripeFailure("insufficient_capabilities_for_transfer", "refused", false, null,
				"Your destination account needs to have the stripe_transfers capability enabled."));
		UUID p = paid("USD", 10_000);
		payouts.onPaymentSucceeded(p);
		Map<String, Object> w = payout(p);
		assertThat(w.get("status")).isEqualTo("FAILED");
		assertThat((String) w.get("failure_reason")).startsWith("insufficient_capabilities_for_transfer: Your destination account");
		assertThat(w.get("next_attempt_at")).isNotNull();
		assertThat(ledger.balances(app, "USD").get(AccountKind.APP_AVAILABLE)).isEqualTo(9_500); // the money stays available
		assertThat(ledger.balances(app, "USD").get(AccountKind.APP_RESERVED)).isZero();
		JsonNode staffView = body(mvc.perform(asStaff(get("/admin/api/v1/withdrawals/" + w.get("id")), "VIEWER")));
		assertThat(staffView.get("status").asString()).isEqualTo("FAILED");
		assertThat(staffView.get("failureReason").asString()).contains("stripe_transfers");

		assertThat(payouts.retryDue()).isZero(); // not before its time
		dueNow(w.get("id"));
		assertThat(payouts.retryDue()).isEqualTo(1);
		assertThat(payout(p).get("status")).isEqualTo("PAID");
		assertThat(fake().transfer((String) payout(p).get("reference"))).containsEntry("idempotencyKey", "payout-" + p + "-r1").containsEntry("destination", acct);
		assertThat(ledger.balances(app, "USD").get(AccountKind.APP_PAID_OUT)).isEqualTo(9_500);

		// staff: retry now
		fake().failNextTransfers(1, new StripeFailure("balance_insufficient", "refused", false, null, "Insufficient funds in Stripe account."));
		UUID p2 = paid("USD", 2_000);
		payouts.onPaymentSucceeded(p2);
		Object id2 = payout(p2).get("id");
		assertThat(payout(p2).get("status")).isEqualTo("FAILED");
		mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id2 + "/retry"), "VIEWER")).andExpect(status().isForbidden());
		JsonNode retried = body(mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id2 + "/retry"), "ADMIN")).andExpect(status().isOk()));
		assertThat(retried.get("status").asString()).isEqualTo("PAID");
		mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id2 + "/retry"), "ADMIN")).andExpect(status().isConflict());
		verify(audit).record(any(), eq("ADMIN"), eq("withdrawal.retry"), eq("withdrawal"), eq(id2.toString()), any(), any());
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void anUnreachableStripeKeepsTheMoneyReservedAndTheSameTransferIsNotMadeTwice() throws Exception {
		String acct = stripeAccount();
		fake().failNextTransfers(1, new StripeFailure("api_connection_error", "stripe unavailable", true, null));
		UUID p = paid("USD", 10_000);
		payouts.onPaymentSucceeded(p);
		Map<String, Object> w = payout(p);
		assertThat(w.get("status")).isEqualTo("PENDING");
		assertThat((String) w.get("failure_reason")).startsWith("retrying:");
		assertThat(ledger.balances(app, "USD").get(AccountKind.APP_RESERVED)).isEqualTo(9_500);
		dueNow(w.get("id"));
		payouts.retryDue();
		assertThat(payout(p).get("status")).isEqualTo("PAID");
		assertThat(fake().transfer((String) payout(p).get("reference"))).containsEntry("idempotencyKey", "payout-" + p); // the same key

		// a transfer whose answer was lost: found on the next attempt instead of made again
		UUID p2 = paid("USD", 3_000);
		String made = stripe.createTransfer(new StripeGateway.TransferRequest(2_850, "USD", acct, null, p2.toString(), Map.of(), "lost-answer-" + p2));
		fake().failNextTransfers(1, new StripeFailure("api_connection_error", "timeout", true, null));
		payouts.onPaymentSucceeded(p2);
		dueNow(payout(p2).get("id"));
		payouts.retryDue();
		assertThat(payout(p2).get("reference")).isEqualTo(made);
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void withoutAnApprovedAccountTheMoneyWaitsAndIsSweptOutOnceOneIsApproved() throws Exception {
		UUID p1 = paid("USD", 10_000);
		UUID p2 = paid("USD", 4_000);
		payouts.onPaymentSucceeded(p1);
		payouts.onPaymentSucceeded(p2);
		assertThat(jdbc.sql("SELECT count(*) FROM withdrawal WHERE app_id = :a").param("a", app).query(Integer.class).single()).isZero();
		assertThat(ledger.balances(app, "USD").get(AccountKind.APP_PENDING)).isEqualTo(9_500 + 3_800);

		stripeAccount(); // approved by Stripe -> the sweep runs after the commit
		assertThat(payout(p1).get("status")).isEqualTo("PAID");
		assertThat(payout(p2).get("status")).isEqualTo("PAID");
		Map<AccountKind, Long> b = ledger.balances(app, "USD");
		assertThat(b.get(AccountKind.APP_PENDING) + b.get(AccountKind.APP_AVAILABLE) + b.get(AccountKind.APP_RESERVED)).isZero();
		assertThat(b.get(AccountKind.APP_PAID_OUT)).isEqualTo(13_300);
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void moneyAlreadyWithdrawnByHandIsNotPaidOutAgain() throws Exception {
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"autoPayout\":{\"ETB\":false}}")).andExpect(status().isOk());
		UUID p = succeededPayment(app, "ETB", 100_000, Instant.now().minus(Duration.ofDays(8)), Instant.now().minus(Duration.ofDays(1))); // net 95 000
		UUID bankId = bank();
		UUID account = UUID.fromString(partner(post("/partner/api/v1/money/payout-accounts/bank").content(
				"{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"1000123456789\",\"accountHolder\":\"Abebe Kebede\"}"), 201).get("id").asString());
		mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + account + "/approve"), "ADMIN").content("{}")).andExpect(status().isOk());
		JsonNode w = partner(post("/partner/api/v1/money/withdrawals").content("{\"appId\":\"" + app + "\",\"currency\":\"ETB\",\"amount\":95000,\"payoutAccountId\":\""
				+ account + "\"}"), 201);
		assertThat(w.get("kind").asString()).isEqualTo("MANUAL");
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"autoPayout\":{\"ETB\":true}}")).andExpect(status().isOk());
		payouts.sweep("ETB");
		assertThat(jdbc.sql("SELECT payout_status FROM payment WHERE id = :p").param("p", p).query(String.class).single()).isEqualTo("NONE");
		assertThat(jdbc.sql("SELECT count(*) FROM withdrawal WHERE app_id = :a AND kind = 'AUTO'").param("a", app).query(Integer.class).single()).isZero();
		assertThat(ledger.check()).isEmpty();
	}

	UUID bank() throws Exception {
		return UUID.fromString(body(mvc.perform(asStaff(post("/admin/api/v1/banks"), "ADMIN").content("""
				{"code":"AP%s","name":{"en":"Awash Bank"},"accountNumberPattern":"^1000\\\\d{9}$"}""".formatted(UUID.randomUUID().toString().substring(0, 6)
			.toUpperCase())))).get("id").asString());
	}

	@Test
	void anEtbPaymentGoesThroughThePlaceholderProviderAndStaffPayItByHand() throws Exception {
		UUID p = paid("ETB", 200_000); // net 190 000
		payouts.onPaymentSucceeded(p);
		assertThat(jdbc.sql("SELECT count(*) FROM withdrawal WHERE app_id = :a").param("a", app).query(Integer.class).single()).isZero(); // no account yet
		UUID bankId = bank();
		UUID account = UUID.fromString(partner(post("/partner/api/v1/money/payout-accounts/bank").content(
				"{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"1000123456789\",\"accountHolder\":\"Abebe Kebede\"}"), 201).get("id").asString());
		mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + account + "/approve"), "ADMIN").content("{}")).andExpect(status().isOk()); // -> sweep

		Map<String, Object> w = payout(p);
		assertThat(w.get("status")).isEqualTo("PENDING_MANUAL");
		assertThat(w.get("provider")).isEqualTo("placeholder");
		assertThat(ledger.balances(app, "ETB").get(AccountKind.APP_RESERVED)).isEqualTo(190_000);
		JsonNode queue = body(mvc.perform(asStaff(get("/admin/api/v1/withdrawals?status=PENDING_MANUAL&appId=" + app), "VIEWER")));
		assertThat(queue.get("items").get(0).get("payoutAccount").get("accountNumber").asString()).isEqualTo("1000123456789");
		assertThat(body(mvc.perform(asStaff(get("/admin/api/v1/money/overview"), "VIEWER"))).get("payouts").get("autoPendingManual").asLong()).isGreaterThanOrEqualTo(1);
		JsonNode paid = body(mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + w.get("id") + "/mark-paid"), "ADMIN").content("{\"reference\":\"FT-AUTO-1\"}"))
			.andExpect(status().isOk()));
		assertThat(paid.get("status").asString()).isEqualTo("PAID");
		assertThat(ledger.balances(app, "ETB").get(AccountKind.APP_PAID_OUT)).isEqualTo(190_000);

		// staff could not pay the next one: rejected, the money is back in the app's balance
		UUID p2 = paid("ETB", 100_000);
		payouts.onPaymentSucceeded(p2);
		Object id2 = payout(p2).get("id");
		JsonNode rejected = body(mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id2 + "/reject"), "ADMIN").content("{\"reason\":\"account closed at the bank\"}"))
			.andExpect(status().isOk()));
		assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
		assertThat(ledger.balances(app, "ETB").get(AccountKind.APP_AVAILABLE)).isEqualTo(95_000);
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void theSwitchPerCurrencyAndKycStopAutomaticPayouts() throws Exception {
		stripeAccount();
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "VIEWER").content("{\"autoPayout\":{\"USD\":false}}")).andExpect(status().isForbidden());
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"autoPayout\":{\"USD\":\"no\"}}")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields.autoPayout").exists());
		JsonNode s = body(mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"autoPayout\":{\"USD\":false}}")).andExpect(status().isOk()));
		assertThat(s.get("autoPayout").get("USD").asBoolean()).isFalse();
		assertThat(s.get("autoPayout").get("ETB").asBoolean()).isTrue();
		verify(audit).record(any(), eq("ADMIN"), eq("payment_settings.set"), any(), any(), any(), any());
		assertThat(partner(get("/partner/api/v1/money/summary"), 200).get("autoPayout").get("USD").asBoolean()).isFalse();

		UUID p = paid("USD", 10_000);
		payouts.onPaymentSucceeded(p);
		assertThat(payouts.sweep(null)).isZero();
		assertThat(ledger.balances(app, "USD").get(AccountKind.APP_PENDING)).isEqualTo(9_500); // stays, with the holding period

		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"autoPayout\":{\"USD\":true}}")).andExpect(status().isOk());
		payable("PENDING"); // KYC not verified: nothing goes out
		assertThat(payouts.sweep("USD")).isZero();
		payable("VERIFIED");
		assertThat(payouts.sweep("USD")).isEqualTo(1);
		assertThat(payout(p).get("status")).isEqualTo("PAID");
		assertThat(List.of(ledger.balances(app, "USD").get(AccountKind.APP_PAID_OUT))).containsExactly(9_500L);
	}

}
