package app.adera.payment.payout;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import app.adera.payment.auth.PartnerMember;
import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.clients.AuditClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Cursor;
import app.adera.payment.common.Fields;
import app.adera.payment.ledger.AccountKind;
import app.adera.payment.ledger.HoldReleaseService;
import app.adera.payment.ledger.LedgerService;
import app.adera.payment.settings.PaymentSettings;
import app.adera.payment.settings.SettingsService;
import app.adera.payment.stripe.StripeFailure;
import app.adera.payment.stripe.StripeGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Payouts. Most are AUTOMATIC ({@code kind} AUTO, one per payment, made by {@link AutoPayoutService}; see there). The rest are
 * MANUAL withdrawals, the fallback: a partner asks for money from one app's available balance to one of their approved payout
 * accounts; staff decide.
 * <pre>
 * REQUESTED --partner cancel--> CANCELLED                     (reserved -> available)
 * REQUESTED --staff reject----> REJECTED                      (reserved -> available)
 * REQUESTED --staff approve---> USD + Stripe account: Stripe transfer -> PAID (reserved -> paid out) or FAILED (reserved -> available)
 *                               ETB + bank account  : APPROVED (staff pay by hand)
 * APPROVED  --staff mark-paid-> PAID                          (reserved -> paid out)
 * APPROVED  --staff reject----> REJECTED                      (could not pay: reserved -> available)
 * AUTO PENDING_MANUAL (ETB, placeholder provider) --staff mark-paid--> PAID ; --staff reject--> REJECTED (reserved -> available)
 * AUTO FAILED --staff retry--> PENDING (sent again)
 * </pre>
 * Requesting reserves the amount at once under the app's ledger lock, so the same money can never be asked for twice.
 */
@Service
public class WithdrawalService {

	private static final Logger log = LoggerFactory.getLogger(WithdrawalService.class);

	public record Withdrawal(UUID id, UUID partnerId, UUID appId, String currency, long amount, UUID payoutAccountId, Map<String, Object> payoutSnapshot,
			String status, String note, String rejectReason, String reference, String failureReason, UUID requestedBy, String requestedByName,
			Instant requestedAt, UUID decidedBy, Instant decidedAt, String decisionNote, Instant paidAt, Instant updatedAt, String kind, UUID paymentId,
			String provider, int attempts, int refusals, Instant nextAttemptAt) {

		public boolean auto() {
			return "AUTO".equals(kind);
		}

	}

	public record Page(List<Withdrawal> items, String nextCursor) {
	}

	static final Set<String> STATUSES = Set.of("REQUESTED", "APPROVED", "PENDING", "PENDING_MANUAL", "PAID", "REJECTED", "FAILED", "CANCELLED");
	static final Set<String> KINDS = Set.of("MANUAL", "AUTO");
	/** Statuses in which money is still on its way to a payout account (the account may not be deleted meanwhile). */
	public static final Set<String> OPEN = Set.of("REQUESTED", "APPROVED", "PENDING", "PENDING_MANUAL");
	private static final Set<String> REQUEST_FIELDS = Set.of("appId", "currency", "amount", "payoutAccountId", "note");

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final LedgerService ledger;
	private final HoldReleaseService releases;
	private final PayoutAccountService accounts;
	private final SettingsService settings;
	private final StripeGateway stripe;
	private final AuditClient audit;
	private final org.springframework.transaction.support.TransactionTemplate tx;
	private final Clock clock;

	public WithdrawalService(JdbcClient jdbc, JsonMapper json, LedgerService ledger, HoldReleaseService releases, PayoutAccountService accounts,
			SettingsService settings, StripeGateway stripe, AuditClient audit, org.springframework.transaction.support.TransactionTemplate tx, Clock clock) {
		this.tx = tx;
		this.jdbc = jdbc;
		this.json = json;
		this.ledger = ledger;
		this.releases = releases;
		this.accounts = accounts;
		this.settings = settings;
		this.stripe = stripe;
		this.audit = audit;
		this.clock = clock;
	}

	// ---- partner ---------------------------------------------------------------------------------------------------------

	/** Validates outside the transaction, releases what is due, then reserves under the lock. */
	public Withdrawal request(PartnerMember member, Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, REQUEST_FIELDS, errors);
		UUID appId = Fields.uuid(body.get("appId"));
		if (appId == null) {
			errors.put("appId", "required: the app whose money to withdraw");
		}
		String currency = Fields.currency(body.get("currency"));
		if (currency == null) {
			errors.put("currency", "required: USD or ETB");
		}
		Long amount = Fields.longValue(body.get("amount"));
		if (amount == null || amount <= 0) {
			errors.put("amount", "required: a whole number of minor units (cents), more than 0");
		}
		UUID accountId = Fields.uuid(body.get("payoutAccountId"));
		if (accountId == null) {
			errors.put("payoutAccountId", "required: one of your approved payout accounts");
		}
		String note = null;
		if (body.get("note") != null) {
			note = Fields.string(body.get("note"), 0, 500);
			if (note == null || !Fields.printable(note)) {
				errors.put("note", "text up to 500 characters");
			}
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		member.requireWithdraw(appId);
		if (!"VERIFIED".equals(member.access().kycStatus())) {
			throw new ApiException(403, "kyc_not_verified");
		}
		PaymentSettings s = settings.get();
		long min = s.minWithdrawal(currency);
		if (amount < min) {
			throw new ApiException(400, "amount_below_minimum", Map.of("fields", Map.of("amount", "at least " + min + " (minor units)"), "minimum", min));
		}
		PayoutAccountService.PayoutAccount account = accounts.find(accountId).filter(a -> a.partnerId().equals(member.partnerId()))
			.orElseThrow(() -> ApiException.withFields(400, "validation_failed", Map.of("payoutAccountId", "not one of your payout accounts")));
		if (!account.currency().equals(currency)) {
			throw ApiException.withFields(400, "currency_mismatch", Map.of("payoutAccountId", "this account is for " + account.currency()));
		}
		if (!"APPROVED".equals(account.status())) {
			throw new ApiException(409, "payout_account_not_approved", Map.of("status", account.status()));
		}
		if (!account.usableAt(clock.instant())) {
			throw new ApiException(409, "payout_account_not_usable_yet", Map.of("usableFrom", String.valueOf(account.usableFrom())));
		}
		releases.releaseDue(List.of(appId));
		String finalNote = note;
		return tx.execute(status -> reserve(member, appId, currency, amount, account, finalNote));
	}

	private Withdrawal reserve(PartnerMember member, UUID appId, String currency, long amount, PayoutAccountService.PayoutAccount account, String note) {
		Map<AccountKind, Long> balances = ledger.lock(appId, currency);
		long available = balances.getOrDefault(AccountKind.APP_AVAILABLE, 0L);
		if (amount > available) {
			throw new ApiException(409, "insufficient_funds", Map.of("available", available));
		}
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.sql("""
				INSERT INTO withdrawal (id, partner_id, app_id, currency, amount, payout_account_id, payout_snapshot, status, note, requested_by,
				  requested_by_name, requested_at, updated_at)
				VALUES (:id, :p, :app, :cur, :amount, :acct, CAST(:snap AS jsonb), 'REQUESTED', :note, :by, :name, :now, :now)""")
			.param("id", id).param("p", member.partnerId()).param("app", appId).param("cur", currency).param("amount", amount).param("acct", account.id())
			.param("snap", json.writeValueAsString(accounts.snapshot(account))).param("note", note).param("by", member.memberId())
			.param("name", member.name()).param("now", now).update();
		ledger.reserve(id, appId, currency, amount, member.memberId());
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", member.partnerId());
		meta.put("appId", appId);
		meta.put("currency", currency);
		meta.put("amount", amount);
		meta.put("payoutAccountId", account.id());
		audit.record(member.memberId().toString(), "PARTNER", "withdrawal.request", "withdrawal", id.toString(), meta, member.ip());
		return find(id).orElseThrow();
	}

	@Transactional
	public Withdrawal cancel(PartnerMember member, UUID id) {
		Withdrawal w = lock(id);
		if (!w.partnerId().equals(member.partnerId())) {
			throw ApiException.notFound();
		}
		member.requireWithdraw(w.appId());
		if (!"REQUESTED".equals(w.status())) {
			throw new ApiException(409, "invalid_state", Map.of("status", w.status()));
		}
		setStatus(id, "CANCELLED", member.memberId(), null, null, null, null);
		ledger.returnReserved(id, w.appId(), w.currency(), w.amount(), member.memberId(), "withdrawal cancelled");
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", member.partnerId());
		meta.put("appId", w.appId());
		meta.put("amount", w.amount());
		meta.put("currency", w.currency());
		audit.record(member.memberId().toString(), "PARTNER", "withdrawal.cancel", "withdrawal", id.toString(), meta, member.ip());
		return find(id).orElseThrow();
	}

	@Transactional(readOnly = true)
	public List<Withdrawal> listForPartner(UUID partnerId, List<UUID> apps, UUID appId, String status) {
		if (status != null && !STATUSES.contains(status)) {
			throw ApiException.validation("status", "one of " + String.join(", ", STATUSES));
		}
		if (apps.isEmpty()) {
			return List.of();
		}
		return jdbc.sql("""
				SELECT * FROM withdrawal WHERE partner_id = :p AND app_id IN (:apps) AND (CAST(:app AS uuid) IS NULL OR app_id = :app)
				  AND (CAST(:s AS text) IS NULL OR status = :s) ORDER BY requested_at DESC LIMIT 500""")
			.param("p", partnerId).param("apps", apps).param("app", appId).param("s", status).query((rs, n) -> map(rs)).list();
	}

	// ---- staff -----------------------------------------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public Page listForStaff(String status, String currency, UUID partnerId, UUID appId, String cursor, int limit) {
		return listForStaff(status, null, currency, partnerId, appId, cursor, limit);
	}

	@Transactional(readOnly = true)
	public Page listForStaff(String status, String kind, String currency, UUID partnerId, UUID appId, String cursor, int limit) {
		if (status != null && !STATUSES.contains(status)) {
			throw ApiException.validation("status", "one of " + String.join(", ", STATUSES));
		}
		if (kind != null && !KINDS.contains(kind)) {
			throw ApiException.validation("kind", "MANUAL or AUTO");
		}
		Cursor c = Cursor.decode(cursor);
		int size = Math.max(1, Math.min(limit, 200));
		List<Withdrawal> rows = jdbc.sql("""
									SELECT * FROM withdrawal WHERE (CAST(:s AS text) IS NULL OR status = :s) AND (CAST(:c AS text) IS NULL OR currency = :c)
					  AND (CAST(:p AS uuid) IS NULL OR partner_id = :p) AND (CAST(:app AS uuid) IS NULL OR app_id = :app)
					  AND (CAST(:k AS text) IS NULL OR kind = :k)
				  AND (CAST(:at AS timestamptz) IS NULL OR (requested_at, id) < (CAST(:at AS timestamptz), CAST(:cid AS uuid)))
				ORDER BY requested_at DESC, id DESC LIMIT :lim""")
							.param("s", status).param("k", kind).param("c", currency).param("p", partnerId).param("app", appId).param("at", c == null ? null : Timestamp.from(c.at()))
			.param("cid", c == null ? null : c.id()).param("lim", size + 1).query((rs, n) -> map(rs)).list();
		String next = null;
		if (rows.size() > size) {
			rows = new ArrayList<>(rows.subList(0, size));
			Withdrawal last = rows.get(rows.size() - 1);
			next = new Cursor(last.requestedAt(), last.id()).encode();
		}
		return new Page(rows, next);
	}

	/**
	 * USD to a Stripe account: the transfer happens now (idempotency key = the withdrawal id, so a retry after a lost answer
	 * cannot pay twice) and the withdrawal ends PAID, or FAILED with the money back in available. ETB: APPROVED, staff then pay
	 * by hand and mark it paid. A Stripe outage answers 503 and leaves it REQUESTED.
	 */
	@Transactional
	public Withdrawal approve(UUID id, Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Withdrawal w = lock(id);
		if (!"REQUESTED".equals(w.status()) || w.auto()) {
			throw new ApiException(409, "invalid_state", Map.of("status", w.status()));
		}
		String note = PayoutAccountService.optionalText(body, "note");
		PayoutAccountService.PayoutAccount account = accounts.find(w.payoutAccountId()).orElseThrow();
		if (!"APPROVED".equals(account.status())) {
			throw new ApiException(409, "payout_account_not_approved", Map.of("status", account.status()));
		}
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", w.partnerId());
		meta.put("appId", w.appId());
		meta.put("amount", w.amount());
		meta.put("currency", w.currency());
		meta.put("note", note);
		if ("STRIPE".equals(account.kind())) {
			try {
				String transfer = stripe.createTransfer(new StripeGateway.TransferRequest(w.amount(), w.currency(), account.stripeAccountId(), null, null,
						Map.of("withdrawalId", id.toString(), "appId", w.appId().toString(), "partnerId", w.partnerId().toString()), "withdrawal-" + id));
				setStatus(id, "PAID", actor.id(), note, transfer, null, null);
				ledger.paidOut(id, w.appId(), w.currency(), w.amount(), actor.id());
				meta.put("transferId", transfer);
				meta.put("result", "PAID");
			}
			catch (StripeFailure e) {
				if (e.temporary()) {
					throw new ApiException(503, "provider_unavailable");
				}
				log.warn("withdrawal {}: Stripe transfer refused: {}", id, e.getMessage());
				setStatus(id, "FAILED", actor.id(), note, null, null, e.code());
				ledger.returnReserved(id, w.appId(), w.currency(), w.amount(), actor.id(), "Stripe transfer failed: " + e.code());
				meta.put("result", "FAILED");
				meta.put("providerCode", e.code());
			}
		}
		else {
			setStatus(id, "APPROVED", actor.id(), note, null, null, null);
			meta.put("result", "APPROVED");
		}
		audit.record(actor.id().toString(), actor.role().name(), "withdrawal.approve", "withdrawal", id.toString(), meta, actor.ip());
		return find(id).orElseThrow();
	}

	@Transactional
	public Withdrawal reject(UUID id, Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Withdrawal w = lock(id);
		if (!Set.of("REQUESTED", "APPROVED", "PENDING_MANUAL").contains(w.status())) {
			throw new ApiException(409, "invalid_state", Map.of("status", w.status()));
		}
		String reason = Fields.string(body == null ? null : body.get("reason"), 3, 500);
		if (reason == null) {
			throw ApiException.validation("reason", "required: 3-500 characters (the partner sees it)");
		}
		setStatus(id, "REJECTED", actor.id(), null, null, reason, null);
		ledger.returnReserved(id, w.appId(), w.currency(), w.amount(), actor.id(), w.auto() ? "automatic payout rejected" : "withdrawal rejected");
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", w.partnerId());
		meta.put("appId", w.appId());
		meta.put("amount", w.amount());
		meta.put("currency", w.currency());
		meta.put("kind", w.kind());
		meta.put("previousStatus", w.status());
		meta.put("reason", reason);
		audit.record(actor.id().toString(), actor.role().name(), "withdrawal.reject", "withdrawal", id.toString(), meta, actor.ip());
		return find(id).orElseThrow();
	}

	/** Staff paid an APPROVED bank withdrawal, or an automatic ETB payout waiting for them (PENDING_MANUAL), by hand: the bank's reference. */
	@Transactional
	public Withdrawal markPaid(UUID id, Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Withdrawal w = lock(id);
		if (!"APPROVED".equals(w.status()) && !"PENDING_MANUAL".equals(w.status())) {
			throw new ApiException(409, "invalid_state", Map.of("status", w.status()));
		}
		String reference = Fields.string(body == null ? null : body.get("reference"), 1, 200);
		if (reference == null || !Fields.printable(reference)) {
			throw ApiException.validation("reference", "required: the bank transfer reference (1-200 characters)");
		}
		String note = PayoutAccountService.optionalText(body, "note");
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.sql("UPDATE withdrawal SET status = 'PAID', reference = :r, decision_note = COALESCE(:n, decision_note), paid_at = :now, updated_at = :now WHERE id = :id")
			.param("r", reference).param("n", note).param("now", now).param("id", id).update();
		ledger.paidOut(id, w.appId(), w.currency(), w.amount(), actor.id(), w.auto() ? "automatic payout paid by hand" : "withdrawal paid");
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", w.partnerId());
		meta.put("appId", w.appId());
		meta.put("amount", w.amount());
		meta.put("currency", w.currency());
		meta.put("reference", reference);
		meta.put("note", note);
		meta.put("kind", w.kind());
		audit.record(actor.id().toString(), actor.role().name(), "withdrawal.mark_paid", "withdrawal", id.toString(), meta, actor.ip());
		return find(id).orElseThrow();
	}

	// ---- shared ----------------------------------------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public Optional<Withdrawal> find(UUID id) {
		return jdbc.sql("SELECT * FROM withdrawal WHERE id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
	}

	Withdrawal lock(UUID id) {
		return jdbc.sql("SELECT * FROM withdrawal WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> map(rs)).optional()
			.orElseThrow(ApiException::notFound);
	}

	private void setStatus(UUID id, String status, UUID by, String note, String reference, String rejectReason, String failure) {
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.sql("""
				UPDATE withdrawal SET status = :s, decided_by = :by, decided_at = :now, decision_note = :note, reference = COALESCE(:ref, reference),
				  reject_reason = COALESCE(:reason, reject_reason), failure_reason = :fail,
				  paid_at = CASE WHEN :s = 'PAID' THEN :now ELSE paid_at END, updated_at = :now WHERE id = :id""")
			.param("s", status).param("by", by).param("now", now).param("note", note).param("ref", reference).param("reason", rejectReason)
			.param("fail", failure).param("id", id).update();
	}

	/** The contract's Withdrawal JSON; {@code staff} adds the full account number staff pay to. */
	public Map<String, Object> view(Withdrawal w, boolean staff) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", w.id());
		out.put("kind", w.kind());
		out.put("partnerId", w.partnerId());
		out.put("appId", w.appId());
		out.put("paymentId", w.paymentId());
		out.put("provider", w.provider());
		out.put("currency", w.currency());
		out.put("amount", w.amount());
		Map<String, Object> account = new LinkedHashMap<>(w.payoutSnapshot());
		if (!staff) {
			account.remove("accountNumber");
		}
		account.put("currentStatus", accounts.find(w.payoutAccountId()).map(PayoutAccountService.PayoutAccount::status).orElse(null));
		out.put("payoutAccount", account);
		out.put("status", w.status());
		out.put("note", w.note());
		out.put("rejectReason", w.rejectReason());
		out.put("failureReason", w.failureReason());
		out.put("reference", w.reference());
		Map<String, Object> by = new LinkedHashMap<>();
		by.put("memberId", w.requestedBy());
		by.put("name", w.requestedByName());
		out.put("requestedBy", by);
		out.put("requestedAt", w.requestedAt());
		out.put("decidedBy", w.decidedBy());
		out.put("decidedAt", w.decidedAt());
		out.put("decisionNote", w.decisionNote());
		out.put("paidAt", w.paidAt());
		if (w.auto()) {
			out.put("attempts", w.attempts());
			out.put("nextAttemptAt", w.nextAttemptAt());
			// "Transferred to Stripe tr_..." / "Paid by hand FT..." / "Waiting for staff to pay" / "Failed: ..."
			out.put("transferred", "PAID".equals(w.status()) && "stripe".equals(w.provider()));
		}
		return out;
	}

	private Withdrawal map(ResultSet rs) throws SQLException {
		return new Withdrawal(rs.getObject("id", UUID.class), rs.getObject("partner_id", UUID.class), rs.getObject("app_id", UUID.class),
				rs.getString("currency"), rs.getLong("amount"), rs.getObject("payout_account_id", UUID.class),
				json.readValue(rs.getString("payout_snapshot"), new TypeReference<Map<String, Object>>() {
				}), rs.getString("status"), rs.getString("note"), rs.getString("reject_reason"), rs.getString("reference"), rs.getString("failure_reason"),
				rs.getObject("requested_by", UUID.class), rs.getString("requested_by_name"), PayoutAccountService.instant(rs, "requested_at"),
				rs.getObject("decided_by", UUID.class), PayoutAccountService.instant(rs, "decided_at"), rs.getString("decision_note"),
									PayoutAccountService.instant(rs, "paid_at"), PayoutAccountService.instant(rs, "updated_at"), rs.getString("kind"),
					rs.getObject("payment_id", UUID.class), rs.getString("provider"), rs.getInt("attempts"), rs.getInt("refusals"),
					PayoutAccountService.instant(rs, "next_attempt_at"));
	}

}
