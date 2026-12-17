package app.adera.payment.payout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.MoneyTestSupport;
import app.adera.payment.ledger.AccountKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;

/**
 * Partner portal money endpoints and the staff side, end to end against Postgres with the fake Stripe provider: role checks,
 * payout accounts (bank pattern, Stripe Connect onboarding, approval, 48 h wait for a changed account), every withdrawal
 * transition and its ledger effect, summary, transactions, statements and CSV.
 */
@SpringBootTest(properties = { "adera.payment.workers-enabled=false", "adera.payment.gateway-secret=" + MoneyTestSupport.GW,
		"adera.payment.stripe-connect-webhook-secret=" + MoneyFlowTests.ACCOUNTS_SECRET })
class MoneyFlowTests extends MoneyTestSupport {

	static final String ACCOUNTS_SECRET = "whsec_accounts_local";

	@org.springframework.beans.factory.annotation.Autowired app.adera.payment.stripe.StripeGateway stripe;

	UUID partnerId;
	UUID app;
	UUID otherApp;
	Member owner;
	UUID bankId;

	@BeforeEach
	void setUp() throws Exception {
		auditWorks();
		partnerId = UUID.randomUUID();
		app = UUID.randomUUID();
		otherApp = UUID.randomUUID();
		owner = member(partnerId, true, "VERIFIED", app, "OWNER", otherApp, "OWNER");
		bankId = UUID.fromString(body(mvc.perform(asStaff(post("/admin/api/v1/banks"), "ADMIN").content("""
				{"code":"CBE%s","name":{"en":"Commercial Bank of Ethiopia","am":"የኢትዮጵያ ንግድ ባንክ"},"accountNumberPattern":"^1000\\\\d{9}$",
				 "accountNumberHint":"13 digits starting with 1000"}""".formatted(UUID.randomUUID().toString().substring(0, 6).toUpperCase().replace("-", "")))))
			.get("id").asString());
	}

	private JsonNode partner(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b, Member m, int expected) throws Exception {
		return body(mvc.perform(asPartner(b, m)).andExpect(status().is(expected)));
	}

	private UUID approvedBankAccount(Member m) throws Exception {
		UUID id = UUID.fromString(partner(post("/partner/api/v1/money/payout-accounts/bank").content(
				"{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"1000 123 456 789\",\"accountHolder\":\"Abebe Kebede\"}"), m, 201)
			.get("id").asString());
		mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + id + "/approve"), "ADMIN").content("{}")).andExpect(status().isOk());
		return id;
	}

	private void available(UUID appId, String currency, long amount) {
		UUID p = succeededPayment(appId, currency, amount, Instant.now().minus(Duration.ofDays(8)), Instant.now().minus(Duration.ofDays(1)));
		assertThat(p).isNotNull();
	}

	@Test
	void requestsWithoutTheGatewayOrAnIdentityAreRefused() throws Exception {
		mvc.perform(get("/partner/api/v1/money/summary").header("X-Partner-User-Id", owner.memberId().toString()).header("X-Partner-Id", partnerId.toString()))
			.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("unauthorized"));
		mvc.perform(get("/partner/api/v1/money/summary").header("X-Gateway-Secret", GW)).andExpect(status().isUnauthorized());
		mvc.perform(get("/admin/api/v1/money/overview").header("X-Gateway-Secret", GW).header("X-Staff-Id", staffId.toString()).header("X-Staff-Role", "GOD"))
			.andExpect(status().isUnauthorized());
		// headers that disagree with partner-service: the member belongs to another partner
		mvc.perform(get("/partner/api/v1/money/summary").header("X-Gateway-Secret", GW).header("X-Partner-User-Id", owner.memberId().toString())
			.header("X-Partner-Id", UUID.randomUUID().toString())).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("not_partner"));
	}

	@Test
	void rolesDecideWhoSeesAndMovesMoney() throws Exception {
		Member developer = member(partnerId, false, "VERIFIED", app, "DEVELOPER");
		Member viewer = member(partnerId, false, "VERIFIED", app, "VIEWER");
		Member manager = member(partnerId, false, "VERIFIED", app, "MANAGER");
		Member finance = member(partnerId, false, "VERIFIED", app, "FINANCE");
		available(app, "ETB", 100_000);
		UUID account = approvedBankAccount(owner);

		partner(get("/partner/api/v1/money/summary"), developer, 403);
		partner(get("/partner/api/v1/money/transactions?appId=" + app), developer, 403);
		partner(get("/partner/api/v1/money/transactions?appId=" + otherApp), viewer, 404);
		assertThat(partner(get("/partner/api/v1/money/summary"), viewer, 200).get("apps")).hasSize(1);
		partner(get("/partner/api/v1/money/transactions?appId=" + app), manager, 200);

		String withdrawal = "{\"appId\":\"" + app + "\",\"currency\":\"ETB\",\"amount\":50000,\"payoutAccountId\":\"" + account + "\"}";
		partner(post("/partner/api/v1/money/withdrawals").content(withdrawal), viewer, 403);
		partner(post("/partner/api/v1/money/withdrawals").content(withdrawal), manager, 403);
		partner(post("/partner/api/v1/money/withdrawals").content(withdrawal), finance, 201);

		String bank = "{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"1000999999999\",\"accountHolder\":\"X Y\"}";
		partner(post("/partner/api/v1/money/payout-accounts/bank").content(bank), finance, 403);
		partner(post("/partner/api/v1/money/payout-accounts/bank").content(bank), manager, 403);
		partner(post("/partner/api/v1/money/payout-accounts/stripe").content("{\"currency\":\"USD\"}"), finance, 403);
		partner(get("/partner/api/v1/money/payout-accounts"), finance, 200);
		partner(get("/partner/api/v1/money/payout-accounts"), developer, 403);
		partner(delete("/partner/api/v1/money/payout-accounts/" + account), finance, 403);
	}

	@Test
	void aBankAccountMustMatchTheBanksPatternAndAChangedAccountWaits48Hours() throws Exception {
		JsonNode bad = partner(post("/partner/api/v1/money/payout-accounts/bank").content(
				"{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"2000123456789\",\"accountHolder\":\"Abebe\"}"), owner, 400);
		assertThat(bad.get("fields").get("accountNumber").asString()).contains("13 digits starting with 1000");
		partner(post("/partner/api/v1/money/payout-accounts/bank").content("{\"currency\":\"USD\",\"bankId\":\"" + bankId
				+ "\",\"accountNumber\":\"1000123456789\",\"accountHolder\":\"Abebe\"}"), owner, 400);

		JsonNode first = partner(post("/partner/api/v1/money/payout-accounts/bank").content(
				"{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"1000123456789\",\"accountHolder\":\"Abebe Kebede\"}"), owner, 201);
		assertThat(first.get("status").asString()).isEqualTo("PENDING_APPROVAL");
		assertThat(first.get("accountMasked").asString()).isEqualTo("****6789");
		assertThat(first.toString()).doesNotContain("1000123456789");
		partner(post("/partner/api/v1/money/payout-accounts/bank").content(
				"{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"1000123456789\",\"accountHolder\":\"Abebe Kebede\"}"), owner, 409);

		mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + first.get("id").asString() + "/approve"), "VIEWER").content("{}")).andExpect(status().isForbidden());
		JsonNode approved = body(mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + first.get("id").asString() + "/approve"), "ADMIN").content("{}"))
			.andExpect(status().isOk()));
		assertThat(approved.get("status").asString()).isEqualTo("APPROVED");
		assertThat(approved.get("accountNumber").asString()).isEqualTo("1000123456789"); // staff see what they pay to
		assertThat(approved.get("usableNow").asBoolean()).isTrue();
		assertThat(approved.get("isDefault").asBoolean()).isTrue();

		JsonNode second = partner(post("/partner/api/v1/money/payout-accounts/bank").content(
				"{\"currency\":\"ETB\",\"bankId\":\"" + bankId + "\",\"accountNumber\":\"1000555555555\",\"accountHolder\":\"Abebe Kebede\"}"), owner, 201);
		JsonNode changed = body(mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + second.get("id").asString() + "/approve"), "ADMIN").content("{}")));
		assertThat(changed.get("usableNow").asBoolean()).isFalse();
		assertThat(Instant.parse(changed.get("usableFrom").asString())).isAfter(Instant.now().plus(Duration.ofHours(47)));
		available(app, "ETB", 100_000);
		JsonNode early = partner(post("/partner/api/v1/money/withdrawals").content("{\"appId\":\"" + app + "\",\"currency\":\"ETB\",\"amount\":50000,\"payoutAccountId\":\""
				+ second.get("id").asString() + "\"}"), owner, 409);
		assertThat(early.get("error").asString()).isEqualTo("payout_account_not_usable_yet");

		mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + second.get("id").asString() + "/reject"), "ADMIN").content("{\"reason\":\"x\"}"))
			.andExpect(status().isBadRequest());
		verify(audit, atLeastOnce()).record(any(), eq("ADMIN"), eq("payout_account.approve"), eq("payout_account"), any(), any(), any());
		verify(audit, atLeastOnce()).record(eq(owner.memberId().toString()), eq("PARTNER"), eq("payout_account.add"), any(), any(), any(), any());
	}

	@Test
	void anEtbWithdrawalIsReservedApprovedAndMarkedPaidByHand() throws Exception {
		available(app, "ETB", 200_000); // net 190 000
		UUID account = approvedBankAccount(owner);
		JsonNode w = partner(post("/partner/api/v1/money/withdrawals").content("{\"appId\":\"" + app
				+ "\",\"currency\":\"ETB\",\"amount\":60000,\"payoutAccountId\":\"" + account + "\",\"note\":\"December\"}"), owner, 201);
		assertThat(w.get("status").asString()).isEqualTo("REQUESTED");
		assertThat(w.get("requestedBy").get("name").asString()).isEqualTo("Owner Name");
		assertThat(w.get("payoutAccount").has("accountNumber")).isFalse();
		Map<AccountKind, Long> b = ledger.balances(app, "ETB");
		assertThat(b.get(AccountKind.APP_AVAILABLE)).isEqualTo(130_000);
		assertThat(b.get(AccountKind.APP_RESERVED)).isEqualTo(60_000);

		String id = w.get("id").asString();
		mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id + "/mark-paid"), "ADMIN").content("{\"reference\":\"FT123\"}")).andExpect(status().isConflict());
		JsonNode approved = body(mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id + "/approve"), "ADMIN").content("{\"note\":\"ok\"}")));
		assertThat(approved.get("status").asString()).isEqualTo("APPROVED");
		assertThat(approved.get("payoutAccount").get("accountNumber").asString()).isEqualTo("1000123456789");
		partner(post("/partner/api/v1/money/withdrawals/" + id + "/cancel"), owner, 409); // only while REQUESTED
		mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id + "/mark-paid"), "ADMIN").content("{}")).andExpect(status().isBadRequest());
		JsonNode paid = body(mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id + "/mark-paid"), "ADMIN").content("{\"reference\":\"FT-2026-0001\"}")));
		assertThat(paid.get("status").asString()).isEqualTo("PAID");
		assertThat(paid.get("reference").asString()).isEqualTo("FT-2026-0001");
		b = ledger.balances(app, "ETB");
		assertThat(b.get(AccountKind.APP_RESERVED)).isZero();
		assertThat(b.get(AccountKind.APP_PAID_OUT)).isEqualTo(60_000);
		mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id + "/reject"), "ADMIN").content("{\"reason\":\"too late\"}")).andExpect(status().isConflict());

		JsonNode summary = partner(get("/partner/api/v1/money/summary"), owner, 200);
		JsonNode row = summary.get("apps").get(0);
		assertThat(row.get("available").asLong()).isEqualTo(130_000);
		assertThat(row.get("lifetimePaidOut").asLong()).isEqualTo(60_000);
		assertThat(row.get("lifetimeGross").asLong()).isEqualTo(200_000);
		assertThat(row.get("lifetimeFees").asLong()).isEqualTo(10_000);
		assertThat(summary.get("totals").get(0).get("currency").asString()).isEqualTo("ETB");
		assertThat(summary.get("minWithdrawalMinor").get("ETB").asLong()).isEqualTo(50_000);
		verify(audit).record(any(), eq("ADMIN"), eq("withdrawal.mark_paid"), eq("withdrawal"), eq(id), any(), any());
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void rejectionsAndCancellationsPutTheMoneyBack() throws Exception {
		available(app, "ETB", 200_000);
		UUID account = approvedBankAccount(owner);
		String req = "{\"appId\":\"" + app + "\",\"currency\":\"ETB\",\"amount\":50000,\"payoutAccountId\":\"" + account + "\"}";
		String a = partner(post("/partner/api/v1/money/withdrawals").content(req), owner, 201).get("id").asString();
		String b = partner(post("/partner/api/v1/money/withdrawals").content(req), owner, 201).get("id").asString();
		assertThat(ledger.balances(app, "ETB").get(AccountKind.APP_AVAILABLE)).isEqualTo(90_000);

		JsonNode rejected = body(mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + a + "/reject"), "ADMIN").content("{\"reason\":\"name mismatch\"}")));
		assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
		assertThat(rejected.get("rejectReason").asString()).isEqualTo("name mismatch");
		assertThat(partner(post("/partner/api/v1/money/withdrawals/" + b + "/cancel"), owner, 200).get("status").asString()).isEqualTo("CANCELLED");
		Map<AccountKind, Long> bal = ledger.balances(app, "ETB");
		assertThat(bal.get(AccountKind.APP_AVAILABLE)).isEqualTo(190_000);
		assertThat(bal.get(AccountKind.APP_RESERVED)).isZero();

		// over the balance, under the minimum, KYC not verified
		assertThat(partner(post("/partner/api/v1/money/withdrawals").content(req.replace("50000", "190001")), owner, 409).get("error").asString())
			.isEqualTo("insufficient_funds");
		assertThat(partner(post("/partner/api/v1/money/withdrawals").content(req.replace("50000", "49999")), owner, 400).get("error").asString())
			.isEqualTo("amount_below_minimum");
		Member unverified = member(partnerId, false, "PENDING", app, "FINANCE");
		assertThat(partner(post("/partner/api/v1/money/withdrawals").content(req), unverified, 403).get("error").asString()).isEqualTo("kyc_not_verified");
		partner(post("/partner/api/v1/money/withdrawals").content("{\"appId\":\"" + app + "\",\"currency\":\"USD\",\"amount\":50000,\"payoutAccountId\":\""
				+ account + "\"}"), owner, 400);
		assertThat(partner(get("/partner/api/v1/money/withdrawals?appId=" + app), owner, 200).get("items")).hasSize(2);
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void aUsdWithdrawalToAStripeAccountIsPaidByTransferOnceStripeActivatedIt() throws Exception {
		available(app, "USD", 10_000); // net 9 500
		JsonNode onboarding = partner(post("/partner/api/v1/money/payout-accounts/stripe").content("{\"currency\":\"USD\"}"), owner, 201);
		assertThat(onboarding.get("onboardingUrl").asString()).contains("/money/payout-accounts?stripe=return&id=");
		String accountId = onboarding.get("payoutAccount").get("id").asString();
		assertThat(onboarding.get("payoutAccount").get("status").asString()).isIn("NEEDS_STRIPE_ONBOARDING", "APPROVED");
		// the partner comes back from Stripe's pages: refresh reads the connected account; transfers active -> approved without staff
		JsonNode refreshed = partner(get("/partner/api/v1/money/payout-accounts/" + accountId + "/refresh"), owner, 200);
		assertThat(refreshed.get("status").asString()).isEqualTo("APPROVED");
		assertThat(refreshed.get("usableNow").asBoolean()).isTrue();
		assertThat(refreshed.get("isDefault").asBoolean()).isTrue();
		assertThat(refreshed.get("stripe").get("transfersActive").asBoolean()).isTrue();
		assertThat(refreshed.get("stripe").get("payoutsEnabled").asBoolean()).isTrue();
		// a second "add" reuses the same connected account
		assertThat(partner(post("/partner/api/v1/money/payout-accounts/stripe").content("{\"currency\":\"USD\"}"), owner, 201).get("payoutAccount").get("id")
			.asString()).isEqualTo(accountId);
		mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + accountId + "/approve"), "ADMIN").content("{}")).andExpect(status().isConflict());

		String id = partner(post("/partner/api/v1/money/withdrawals").content("{\"appId\":\"" + app + "\",\"currency\":\"USD\",\"amount\":5000,\"payoutAccountId\":\""
				+ accountId + "\"}"), owner, 201).get("id").asString();
		JsonNode paid = body(mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id + "/approve"), "ADMIN")).andExpect(status().isOk()));
		assertThat(paid.get("status").asString()).isEqualTo("PAID");
		assertThat(paid.get("reference").asString()).startsWith("tr_fake_");
		Map<AccountKind, Long> b = ledger.balances(app, "USD");
		assertThat(b.get(AccountKind.APP_PAID_OUT)).isEqualTo(5_000);
		assertThat(b.get(AccountKind.APP_AVAILABLE)).isEqualTo(4_500);
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void aStripeAccountIsApprovedWhenAThinV2EventSaysItsTransfersAreActive() throws Exception {
		JsonNode onboarding = partner(post("/partner/api/v1/money/payout-accounts/stripe").content("{\"currency\":\"USD\"}"), owner, 201);
		String id = onboarding.get("payoutAccount").get("id").asString();
		String acct = onboarding.get("payoutAccount").get("stripe").get("accountId").asString();
		app.adera.payment.stripe.FakeStripeGateway fake = (app.adera.payment.stripe.FakeStripeGateway) stripe;
		// as if the partner had not finished Stripe's pages yet
		fake.setTransfersActive(acct, false);
		jdbc.sql("UPDATE payout_account SET status = 'NEEDS_STRIPE_ONBOARDING', is_default = FALSE, decided_at = NULL, usable_from = NULL WHERE id = CAST(:id AS uuid)")
			.param("id", id).update();
		String payload = "{\"id\":\"evt_test_" + UUID.randomUUID().toString().replace("-", "") + "\",\"object\":\"v2.core.event\","
				+ "\"type\":\"v2.core.account[configuration.recipient].capability_status_updated\",\"livemode\":false,"
				+ "\"related_object\":{\"id\":\"" + acct + "\",\"type\":\"v2.core.account\",\"url\":\"/v2/core/accounts/" + acct + "\"}}";
		thinEvent(payload, ACCOUNTS_SECRET).andExpect(status().isOk());
		assertThat(partner(get("/partner/api/v1/money/payout-accounts"), owner, 200).get(0).get("status").asString()).isEqualTo("NEEDS_STRIPE_ONBOARDING");

		fake.setTransfersActive(acct, true);
		thinEvent(payload.replace("evt_test_", "evt_test_2"), "whsec_wrong").andExpect(status().isBadRequest());
		thinEvent(payload.replace("evt_test_", "evt_test_2"), ACCOUNTS_SECRET).andExpect(status().isOk());
		JsonNode a = partner(get("/partner/api/v1/money/payout-accounts"), owner, 200).get(0);
		assertThat(a.get("status").asString()).isEqualTo("APPROVED");
		assertThat(a.get("isDefault").asBoolean()).isTrue();
		assertThat(a.get("stripe").get("transfersStatus").asString()).isEqualTo("active");
		// staff can still disable it
		JsonNode rejected = body(mvc.perform(asStaff(post("/admin/api/v1/payout-accounts/" + id + "/reject"), "ADMIN").content("{\"reason\":\"not this company\"}"))
			.andExpect(status().isOk()));
		assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
	}

	private org.springframework.test.web.servlet.ResultActions thinEvent(String payload, String secret) throws Exception {
		long ts = Instant.now().getEpochSecond();
		javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
		mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
		String sig = java.util.HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		return mvc.perform(post("/webhooks/stripe/accounts").header("X-Gateway-Secret", GW).header("Stripe-Signature", "t=" + ts + ",v1=" + sig)
			.contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(payload));
	}

	@Test
	void anAuditFailureUndoesTheDecision() throws Exception {
		available(app, "ETB", 200_000);
		UUID account = approvedBankAccount(owner);
		String id = partner(post("/partner/api/v1/money/withdrawals").content("{\"appId\":\"" + app + "\",\"currency\":\"ETB\",\"amount\":50000,\"payoutAccountId\":\""
				+ account + "\"}"), owner, 201).get("id").asString();
		auditDown();
		mvc.perform(asStaff(post("/admin/api/v1/withdrawals/" + id + "/reject"), "ADMIN").content("{\"reason\":\"no reason really\"}"))
			.andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error").value("audit_unavailable"));
		auditWorks();
		assertThat(body(mvc.perform(asStaff(get("/admin/api/v1/withdrawals/" + id), "VIEWER"))).get("status").asString()).isEqualTo("REQUESTED");
		assertThat(ledger.balances(app, "ETB").get(AccountKind.APP_RESERVED)).isEqualTo(50_000);
	}

	@Test
	void transactionsStatementsAndCsvShowOnlyTheMembersApps() throws Exception {
		UUID p1 = succeededPayment(app, "USD", 10_000, Instant.now().minus(Duration.ofDays(8)), Instant.now().minus(Duration.ofDays(1)));
		succeededPayment(app, "USD", 2_000, Instant.now(), Instant.now().plus(Duration.ofDays(7)));
		succeededPayment(UUID.randomUUID(), "USD", 7_000, Instant.now(), Instant.now()); // someone else's app
		Member viewer = member(partnerId, false, "VERIFIED", app, "VIEWER");

		JsonNode page = partner(get("/partner/api/v1/money/transactions?limit=1"), viewer, 200);
		assertThat(page.get("items")).hasSize(1);
		assertThat(page.get("nextCursor").isNull()).isFalse();
		JsonNode page2 = partner(get("/partner/api/v1/money/transactions?limit=1&cursor=" + page.get("nextCursor").asString()), viewer, 200);
		assertThat(page2.get("items")).hasSize(1);
		assertThat(page2.get("nextCursor").isNull()).isTrue();
		JsonNode one = partner(get("/partner/api/v1/money/transactions/" + p1), viewer, 200);
		assertThat(one.get("fee").asLong()).isEqualTo(500);
		assertThat(one.get("net").asLong()).isEqualTo(9_500);
		assertThat(one.get("cardLast4").asString()).isEqualTo("4242");
		assertThat(one.has("userId")).isFalse();
		assertThat(one.get("timeline")).isNotEmpty();

		partner(get("/partner/api/v1/money/summary"), viewer, 200); // releases p1 on read
		JsonNode st = partner(get("/partner/api/v1/money/statement?appId=" + app + "&currency=USD"), viewer, 200);
		assertThat(st.get("lines")).hasSize(3); // two payments and one release
		assertThat(st.get("closing").get("available").asLong()).isEqualTo(9_500);
		assertThat(st.get("closing").get("pending").asLong()).isEqualTo(1_900);
		assertThat(st.get("closing").get("total").asLong()).isEqualTo(11_400);

		mvc.perform(asPartner(get("/partner/api/v1/money/transactions.csv?appId=" + app), viewer)).andExpect(status().isOk())
			.andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("transactions.csv")))
			.andExpect(content().string(org.hamcrest.Matchers.startsWith("paymentId,appId,orderRef")))
			.andExpect(content().string(org.hamcrest.Matchers.containsString("100.00")));
		mvc.perform(asPartner(get("/partner/api/v1/money/statement.csv?appId=" + app + "&currency=USD"), viewer)).andExpect(status().isOk())
			.andExpect(content().string(org.hamcrest.Matchers.containsString("HOLD_RELEASED")));
		partner(get("/partner/api/v1/money/statement?appId=" + app), viewer, 400);

		JsonNode overview = body(mvc.perform(asStaff(get("/admin/api/v1/money/overview"), "VIEWER")).andExpect(status().isOk()));
		assertThat(overview.get("totals")).isNotEmpty();
		assertThat(body(mvc.perform(asStaff(get("/admin/api/v1/money/ledger-check"), "VIEWER"))).get("ok").asBoolean()).isTrue();
		JsonNode staffList = body(mvc.perform(asStaff(get("/admin/api/v1/payments?appId=" + app), "VIEWER")));
		assertThat(staffList.get("items").get(0).has("userId")).isTrue();
	}

	@Test
	void settingsAndBanksAreStaffControlled() throws Exception {
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "VIEWER").content("{\"holdDays\":3}")).andExpect(status().isForbidden());
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"paymentsKillAll\":true}")).andExpect(status().isForbidden());
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"holdDays\":91,\"feeBps\":{\"USD\":{\"card\":-1}},\"nope\":1}"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.holdDays").exists()).andExpect(jsonPath("$.fields.feeBps").exists())
			.andExpect(jsonPath("$.fields.nope").exists());
		JsonNode s = body(mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "ADMIN").content("{\"holdDays\":3,\"feeBps\":{\"ETB\":{\"card\":350}}}"))
			.andExpect(status().isOk()));
		assertThat(s.get("holdDays").asInt()).isEqualTo(3);
		assertThat(s.get("feeBps").get("ETB").get("card").asInt()).isEqualTo(350);
		assertThat(s.get("feeBps").get("USD").get("card").asInt()).isEqualTo(500);
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "SUPER_ADMIN").content("{\"paymentsKillAll\":true}")).andExpect(status().isOk())
			.andExpect(jsonPath("$.paymentsKillAll").value(true));
		mvc.perform(asStaff(put("/admin/api/v1/payment-settings"), "SUPER_ADMIN").content("{\"paymentsKillAll\":false,\"holdDays\":7,\"feeBps\":{\"ETB\":{\"card\":500}}}"))
			.andExpect(status().isOk());
		verify(audit, atLeastOnce()).record(any(), any(), eq("payment_settings.set"), any(), any(), any(), any());

		mvc.perform(asStaff(post("/admin/api/v1/banks"), "ADMIN").content("{\"code\":\"x\",\"name\":{},\"accountNumberPattern\":\"([\"}"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.accountNumberPattern").value("is not a valid regular expression"));
		mvc.perform(asStaff(patch("/admin/api/v1/banks/" + bankId), "ADMIN").content("{\"visible\":false}")).andExpect(status().isOk());
		assertThat(partner(get("/partner/api/v1/money/banks"), owner, 200).toString()).doesNotContain(bankId.toString());
		mvc.perform(asStaff(patch("/admin/api/v1/banks/" + bankId), "VIEWER").content("{\"visible\":true}")).andExpect(status().isForbidden());
	}

}
