package app.adera.payment.payout;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.clients.AuditClient;
import app.adera.payment.clients.PartnerAccessClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.ledger.AccountKind;
import app.adera.payment.ledger.HoldReleaseService;
import app.adera.payment.ledger.LedgerService;
import app.adera.payment.payout.local.LocalPayoutProvider;
import app.adera.payment.settings.SettingsService;
import app.adera.payment.stripe.StripeFailure;
import app.adera.payment.stripe.StripeGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Automatic settlement (the owner's decision of 2026-12-17). When a payment succeeds, Adera keeps its fee (frozen on the payment)
 * and pays the net out at once, one payout ({@code withdrawal.kind = AUTO}) per payment, to the partner's approved default payout
 * account for the currency:
 * <ul>
 * <li>USD: a Stripe transfer to the partner's connected account, {@code source_transaction} = the payment's charge (so it goes out
 * before the funds are available), {@code transfer_group} = the payment id, idempotency key from the payment id. No holding
 * period. Stripe then pays the partner's bank on its own schedule.</li>
 * <li>ETB: a payout through the {@link LocalPayoutProvider} (today the placeholder: PENDING_MANUAL, staff pay by hand and mark it
 * paid in the withdrawals queue).</li>
 * </ul>
 * Ledger: the payment is released at once (pending -> available), its net reserved (available -> reserved), then paid out (reserved
 * -> paid out), each journal with memo "automatic payout". A refusal puts the money back in available (FAILED, the provider's
 * message kept for staff) and the payout is retried with backoff (5 min doubling, at most 6 h apart, 10 times; staff can retry it
 * at once). A provider that cannot be reached leaves it PENDING (money reserved, same idempotency key) and it is sent again (1 min
 * doubling, at most 1 h apart); before any second attempt Stripe is asked whether the transfer already exists.
 * <p>
 * Nothing is paid out while the currency's switch (Payment settings) is off, the app has no partner, the partner is not ACTIVE and
 * KYC VERIFIED, or the partner has no approved and usable default account for the currency: the money then stays in the app's
 * balance (manual withdrawals still work, with the holding period). The sweep (every minute, and at once when an account is
 * approved) pays out those payments as soon as the money has somewhere to go. Automatic payouts are recorded by the ledger and the
 * payout rows (the central audit log has staff and partner actions; staff retries are audited).
 */
@Service
public class AutoPayoutService {

	private static final Logger log = LoggerFactory.getLogger(AutoPayoutService.class);
	static final String MEMO = "automatic payout";
	static final int MAX_REFUSALS = 10;
	static final String NAME = "Automatic payout";

	/** Where an app's money in one currency goes now. */
	record Target(UUID partnerId, PayoutAccountService.PayoutAccount account, String provider) {
	}

	private final JdbcClient jdbc;
	private final tools.jackson.databind.json.JsonMapper json;
	private final LedgerService ledger;
	private final HoldReleaseService releases;
	private final PayoutAccountService accounts;
	private final WithdrawalService withdrawals;
	private final SettingsService settings;
	private final PartnerAccessClient partners;
	private final StripeGateway stripe;
	private final LocalPayoutProvider local;
	private final AuditClient audit;
	/**
	 * Every write here goes through this, always a NEW transaction: this code also runs right after another transaction committed
	 * (the account-approved event), where a plain statement or REQUIRED would land on that finished transaction's connection.
	 */
	private final TransactionTemplate tx;
	private final Clock clock;

	public AutoPayoutService(JdbcClient jdbc, tools.jackson.databind.json.JsonMapper json, LedgerService ledger, HoldReleaseService releases,
			PayoutAccountService accounts, WithdrawalService withdrawals, SettingsService settings, PartnerAccessClient partners, StripeGateway stripe,
			LocalPayoutProvider local, AuditClient audit, PlatformTransactionManager txManager, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.ledger = ledger;
		this.releases = releases;
		this.accounts = accounts;
		this.withdrawals = withdrawals;
		this.settings = settings;
		this.partners = partners;
		this.stripe = stripe;
		this.local = local;
		this.audit = audit;
		this.tx = new TransactionTemplate(txManager);
		this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.clock = clock;
	}

	// ---- starting a payout -----------------------------------------------------------------------------------------------

	/** Right after a payment's success was committed. Never throws: whatever does not happen now, the sweep and retry job do later. */
	public void onPaymentSucceeded(UUID paymentId) {
		try {
			UUID payout = start(paymentId);
			if (payout != null) {
				send(payout);
			}
		}
		catch (RuntimeException e) {
			log.warn("payment {}: automatic payout not started now ({}); the sweep tries again", paymentId, e.toString());
		}
	}

	/** Creates the payment's automatic payout if it has none and its money has somewhere to go. Returns the payout id, or null. */
	public UUID start(UUID paymentId) {
		Map<String, Object> p = jdbc.sql("SELECT app_id, currency FROM payment WHERE id = :id AND status = 'SUCCEEDED' AND payout_status IS NULL")
			.param("id", paymentId).query().listOfRows().stream().findFirst().orElse(null);
		if (p == null) {
			return null;
		}
		Target target = target((UUID) p.get("app_id"), (String) p.get("currency"));
		return target == null ? null : tx.execute(st -> create(paymentId, target));
	}

	/** Null when the money stays in the balance: switch off, no payable partner, no approved and usable default account. */
	Target target(UUID appId, String currency) {
		if (!settings.get().autoPayout(currency)) {
			return null;
		}
		PartnerAccessClient.AppPartner partner = partners.appPartner(appId).orElse(null);
		if (partner == null || !partner.payable()) {
			return null;
		}
		PayoutAccountService.PayoutAccount account = accounts.defaultAccount(partner.partnerId(), currency).orElse(null);
		if (account == null || !account.usableAt(clock.instant())) {
			return null;
		}
		if ("STRIPE".equals(account.kind()) && "USD".equals(currency)) {
			return new Target(partner.partnerId(), account, "stripe");
		}
		if ("BANK".equals(account.kind()) && "ETB".equals(currency)) {
			return new Target(partner.partnerId(), account, local.name());
		}
		return null;
	}

	/** In a transaction: release the payment now, reserve its net (or what is left of it) for a new AUTO payout. */
	private UUID create(UUID paymentId, Target target) {
		Map<String, Object> p = jdbc.sql("""
				SELECT app_id, currency, net, released_at FROM payment WHERE id = :id AND status = 'SUCCEEDED' AND payout_status IS NULL FOR UPDATE""")
			.param("id", paymentId).query().listOfRows().stream().findFirst().orElse(null);
		if (p == null) {
			return null; // someone else (the sweep, the success hook) got there first
		}
		UUID appId = (UUID) p.get("app_id");
		String currency = (String) p.get("currency");
		long net = ((Number) p.get("net")).longValue();
		ledger.lock(appId, currency);
		if (p.get("released_at") == null) {
			releases.release(paymentId, true, MEMO + ": no holding period");
		}
		long available = ledger.lock(appId, currency).getOrDefault(AccountKind.APP_AVAILABLE, 0L);
		long amount = Math.min(net, available);
		Timestamp now = Timestamp.from(clock.instant());
		if (amount <= 0) {
			// the partner already took this money out by hand (a manual withdrawal of the balance)
			jdbc.sql("UPDATE payment SET payout_status = 'NONE' WHERE id = :id").param("id", paymentId).update();
			return null;
		}
		UUID id = UUID.randomUUID();
		jdbc.sql("""
				INSERT INTO withdrawal (id, kind, partner_id, app_id, currency, amount, payout_account_id, payout_snapshot, status, payment_id, provider,
				  requested_by, requested_by_name, requested_at, next_attempt_at, updated_at)
				VALUES (:id, 'AUTO', :p, :app, :cur, :amount, :acct, CAST(:snap AS jsonb), 'PENDING', :payment, :provider, NULL, :name, :now, :now, :now)""")
			.param("id", id).param("p", target.partnerId()).param("app", appId).param("cur", currency).param("amount", amount)
			.param("acct", target.account().id()).param("snap", json.writeValueAsString(accounts.snapshot(target.account()))).param("payment", paymentId)
			.param("provider", target.provider()).param("name", NAME).param("now", now).update();
		ledger.reserve(id, appId, currency, amount, null, MEMO);
		jdbc.sql("UPDATE payment SET payout_status = 'AUTO', payout_id = :w WHERE id = :id").param("w", id).param("id", paymentId).update();
		log.info("payment {}: automatic payout {} of {} {} to {} ({})", paymentId, id, amount, currency, target.account().id(), target.provider());
		return id;
	}

	// ---- sending ---------------------------------------------------------------------------------------------------------

	/** Sends a PENDING payout to its provider (unless another worker holds it). Returns its status afterwards, or null if not sent. */
	public String send(UUID id) {
		Instant now = clock.instant();
		Integer claimed = tx.execute(st -> jdbc.sql("""
				UPDATE withdrawal SET locked_until = :until, attempts = attempts + 1, updated_at = :now
				WHERE id = :id AND kind = 'AUTO' AND status = 'PENDING' AND (locked_until IS NULL OR locked_until < :now)""")
			.param("until", Timestamp.from(now.plus(Duration.ofMinutes(2)))).param("now", Timestamp.from(now)).param("id", id).update());
		if (claimed == null || claimed == 0) {
			return null;
		}
		WithdrawalService.Withdrawal w = withdrawals.find(id).orElseThrow();
		try {
			if ("stripe".equals(w.provider())) {
				sendStripe(w);
			}
			else {
				sendLocal(w);
			}
		}
		catch (RuntimeException e) {
			log.warn("payout {}: unexpected error, retried later: {}", id, e.toString());
			postpone(w, "error: " + e.getMessage());
		}
		return withdrawals.find(id).map(WithdrawalService.Withdrawal::status).orElse(null);
	}

	private void sendStripe(WithdrawalService.Withdrawal w) {
		String destination = (String) w.payoutSnapshot().get("stripeAccountId");
		String charge = jdbc.sql("SELECT provider_charge_id FROM payment WHERE id = :id").param("id", w.paymentId()).query(String.class).optional()
			.orElse(null);
		String group = w.paymentId().toString();
		Map<String, String> metadata = new LinkedHashMap<>();
		metadata.put("paymentId", w.paymentId().toString());
		metadata.put("payoutId", w.id().toString());
		metadata.put("appId", w.appId().toString());
		metadata.put("partnerId", w.partnerId().toString());
		try {
			// a second attempt: did an earlier one reach Stripe after all (its answer lost)?
			String transfer = w.attempts() > 1 ? stripe.findTransfer(group, destination) : null;
			if (transfer == null) {
				transfer = stripe.createTransfer(new StripeGateway.TransferRequest(w.amount(), w.currency(), destination, charge, group, metadata,
						"payout-" + w.paymentId() + (w.refusals() > 0 ? "-r" + w.refusals() : "")));
			}
			paid(w, transfer);
		}
		catch (StripeFailure e) {
			if (e.temporary()) {
				postpone(w, e.providerMessage());
			}
			else {
				refused(w, e.code(), e.providerMessage());
			}
		}
	}

	private void sendLocal(WithdrawalService.Withdrawal w) {
		LocalPayoutProvider.Result r;
		try {
			r = w.reference() == null
					? local.initiate(new LocalPayoutProvider.Payout(w.id(), w.partnerId(), w.appId(), w.paymentId(), w.currency(), w.amount(), w.payoutSnapshot()))
					: local.status(w.reference());
		}
		catch (RuntimeException e) {
			postpone(w, local.name() + " unreachable: " + e.getMessage());
			return;
		}
		switch (r == null ? "" : r.status()) {
			case "PAID" -> paid(w, r.reference());
			case "PENDING_MANUAL" -> waitForStaff(w);
			case "PENDING" -> tx.executeWithoutResult(st -> jdbc.sql("""
					UPDATE withdrawal SET reference = COALESCE(:ref, reference), next_attempt_at = :next, locked_until = NULL, updated_at = :now
					WHERE id = :id AND status = 'PENDING'""").param("ref", r.reference())
				.param("next", Timestamp.from(clock.instant().plus(Duration.ofMinutes(5)))).param("now", Timestamp.from(clock.instant()))
				.param("id", w.id()).update());
			case "FAILED" -> refused(w, "provider_refused", r.message());
			default -> postpone(w, local.name() + " answered " + (r == null ? "nothing" : r.status()));
		}
	}

	private void paid(WithdrawalService.Withdrawal w, String reference) {
		tx.executeWithoutResult(st -> {
			WithdrawalService.Withdrawal locked = withdrawals.lock(w.id());
			if (!"PENDING".equals(locked.status())) {
				return;
			}
			Timestamp now = Timestamp.from(clock.instant());
			jdbc.sql("""
					UPDATE withdrawal SET status = 'PAID', reference = :ref, failure_reason = NULL, paid_at = :now, decided_at = :now, locked_until = NULL,
					  next_attempt_at = NULL, updated_at = :now WHERE id = :id""").param("ref", reference).param("now", now).param("id", w.id()).update();
			ledger.paidOut(w.id(), w.appId(), w.currency(), w.amount(), null, MEMO);
		});
		log.info("payout {}: PAID {} {} ({} {})", w.id(), w.amount(), w.currency(), w.provider(), reference);
	}

	private void waitForStaff(WithdrawalService.Withdrawal w) {
		Timestamp now = Timestamp.from(clock.instant());
		tx.executeWithoutResult(st -> jdbc.sql("""
				UPDATE withdrawal SET status = 'PENDING_MANUAL', locked_until = NULL, next_attempt_at = NULL, decided_at = :now, updated_at = :now
				WHERE id = :id AND status = 'PENDING'""").param("now", now).param("id", w.id()).update());
	}

	/** The provider could not be reached: stays PENDING (money reserved), sent again later with the same idempotency key. */
	private void postpone(WithdrawalService.Withdrawal w, String message) {
		Duration wait = Duration.ofMinutes(1).multipliedBy(1L << Math.min(Math.max(w.attempts() - 1, 0), 6));
		if (wait.compareTo(Duration.ofHours(1)) > 0) {
			wait = Duration.ofHours(1);
		}
		Instant now = clock.instant();
		Instant next = now.plus(wait);
		tx.executeWithoutResult(st -> jdbc.sql("""
				UPDATE withdrawal SET next_attempt_at = :next, locked_until = NULL, failure_reason = :why, updated_at = :now
				WHERE id = :id AND status = 'PENDING'""").param("next", Timestamp.from(next)).param("why", truncate("retrying: " + message))
			.param("now", Timestamp.from(now)).param("id", w.id()).update());
		log.warn("payout {}: {} unreachable ({}), next try in {}", w.id(), w.provider(), message, wait);
	}

	/** The provider refused: FAILED with its message, the money back in available, retried later with backoff. */
	private void refused(WithdrawalService.Withdrawal w, String code, String message) {
		tx.executeWithoutResult(st -> {
			WithdrawalService.Withdrawal locked = withdrawals.lock(w.id());
			if (!"PENDING".equals(locked.status())) {
				return;
			}
			int refusals = locked.refusals() + 1;
			Instant now = clock.instant();
			Instant next = null;
			if (refusals < MAX_REFUSALS) {
				Duration wait = Duration.ofMinutes(5).multipliedBy(1L << Math.min(refusals - 1, 7));
				next = now.plus(wait.compareTo(Duration.ofHours(6)) > 0 ? Duration.ofHours(6) : wait);
			}
			jdbc.sql("""
					UPDATE withdrawal SET status = 'FAILED', failure_reason = :why, refusals = :n, next_attempt_at = :next, locked_until = NULL,
					  decided_at = :now, updated_at = :now WHERE id = :id""")
				.param("why", truncate(code + ": " + message)).param("n", refusals).param("next", next == null ? null : Timestamp.from(next))
				.param("now", Timestamp.from(now)).param("id", w.id()).update();
			ledger.returnReserved(w.id(), w.appId(), w.currency(), w.amount(), null, MEMO + " failed: " + code);
		});
		log.warn("payout {}: {} refused ({}: {}); money back in available, retried later", w.id(), w.provider(), code, message);
	}

	// ---- retries ---------------------------------------------------------------------------------------------------------

	/** The retry job: PENDING payouts whose time has come are sent again, FAILED ones re-armed and sent. Returns how many were tried. */
	public int retryDue() {
		Timestamp now = Timestamp.from(clock.instant());
		List<UUID> pending = jdbc.sql("""
				SELECT id FROM withdrawal WHERE kind = 'AUTO' AND status = 'PENDING' AND next_attempt_at <= :now
				  AND (locked_until IS NULL OR locked_until < :now) ORDER BY next_attempt_at LIMIT 100""").param("now", now).query(UUID.class).list();
		List<UUID> failed = jdbc.sql("""
				SELECT id FROM withdrawal WHERE kind = 'AUTO' AND status = 'FAILED' AND next_attempt_at <= :now ORDER BY next_attempt_at LIMIT 100""")
			.param("now", now).query(UUID.class).list();
		int n = 0;
		for (UUID id : pending) {
			send(id);
			n++;
		}
		for (UUID id : failed) {
			if (Boolean.TRUE.equals(tx.execute(st -> rearm(id, null)))) {
				send(id);
				n++;
			}
		}
		return n;
	}

	/** Staff: send a FAILED automatic payout again now. Audited (withdrawal.retry). */
	public WithdrawalService.Withdrawal retryNow(UUID id, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Boolean armed = tx.execute(st -> {
			WithdrawalService.Withdrawal w = withdrawals.lock(id);
			if (!w.auto() || !"FAILED".equals(w.status())) {
				throw new ApiException(409, "invalid_state", Map.of("status", w.status()));
			}
			boolean ok = rearm(id, actor.id());
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("partnerId", w.partnerId());
			meta.put("appId", w.appId());
			meta.put("amount", w.amount());
			meta.put("currency", w.currency());
			meta.put("previousFailure", w.failureReason());
			meta.put("result", ok ? "SENT_AGAIN" : "NOT_RETRIED");
			audit.record(actor.id().toString(), actor.role().name(), "withdrawal.retry", "withdrawal", id.toString(), meta, actor.ip());
			return ok;
		});
		if (Boolean.TRUE.equals(armed)) {
			send(id);
		}
		return withdrawals.find(id).orElseThrow();
	}

	/**
	 * In a transaction: a FAILED payout becomes PENDING again with its money reserved. When the money is no longer available (taken
	 * out by hand) it stays FAILED and is not retried; when its payout account is no longer approved it is CANCELLED and the payment
	 * goes back to the sweep (paid to the partner's next approved account).
	 */
	private boolean rearm(UUID id, UUID by) {
		WithdrawalService.Withdrawal w = withdrawals.lock(id);
		if (!w.auto() || !"FAILED".equals(w.status())) {
			return false;
		}
		Timestamp now = Timestamp.from(clock.instant());
		String accountStatus = accounts.find(w.payoutAccountId()).map(PayoutAccountService.PayoutAccount::status).orElse("DISABLED");
		if (!"APPROVED".equals(accountStatus)) {
			jdbc.sql("""
					UPDATE withdrawal SET status = 'CANCELLED', next_attempt_at = NULL, failure_reason = :why, updated_at = :now WHERE id = :id""")
				.param("why", truncate(w.failureReason() + " (cancelled: the payout account is " + accountStatus + ")")).param("now", now).param("id", id)
				.update();
			jdbc.sql("UPDATE payment SET payout_status = NULL, payout_id = NULL WHERE id = :p AND payout_id = :w").param("p", w.paymentId()).param("w", id)
				.update();
			return false;
		}
		long available = ledger.lock(w.appId(), w.currency()).getOrDefault(AccountKind.APP_AVAILABLE, 0L);
		if (available < w.amount()) {
			jdbc.sql("UPDATE withdrawal SET next_attempt_at = NULL, failure_reason = :why, updated_at = :now WHERE id = :id")
				.param("why", truncate(w.failureReason() + " (not retried: the money is no longer in the app's available balance)")).param("now", now)
				.param("id", id).update();
			return false;
		}
		ledger.reserve(id, w.appId(), w.currency(), w.amount(), by, MEMO + " retried");
		jdbc.sql("UPDATE withdrawal SET status = 'PENDING', next_attempt_at = :now, locked_until = NULL, updated_at = :now WHERE id = :id")
			.param("now", now).param("id", id).update();
		return true;
	}

	// ---- the sweep -------------------------------------------------------------------------------------------------------

	/** A payout account was approved: pay out what the partner's apps hold in that currency (after the approval committed). */
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	void onAccountActivated(PayoutAccountActivated event) {
		try {
			int n = sweep(event.currency());
			if (n > 0) {
				log.info("payout account {} approved: {} payment(s) of partner {} paid out", event.payoutAccountId(), n, event.partnerId());
			}
		}
		catch (RuntimeException e) {
			log.warn("payout account {} approved: sweep failed now ({}); the job tries again", event.payoutAccountId(), e.toString());
		}
	}

	/**
	 * Pays out every succeeded payment not paid out yet whose money now has somewhere to go (currency null = both). At most 100
	 * payments per app and currency per call. Returns how many payouts were started.
	 */
	public int sweep(String currency) {
		List<Map<String, Object>> groups = jdbc.sql("""
				SELECT DISTINCT app_id, currency FROM payment WHERE status = 'SUCCEEDED' AND payout_status IS NULL
				  AND (CAST(:c AS text) IS NULL OR currency = :c) LIMIT 500""").param("c", currency).query().listOfRows();
		int started = 0;
		for (Map<String, Object> g : groups) {
			UUID appId = (UUID) g.get("app_id");
			String cur = (String) g.get("currency");
			Target target;
			try {
				target = target(appId, cur);
			}
			catch (UpstreamUnavailableException e) {
				log.warn("sweep: app {} skipped ({})", appId, e.getMessage());
				continue;
			}
			if (target == null) {
				continue;
			}
			List<UUID> due = jdbc.sql("""
					SELECT id FROM payment WHERE app_id = :app AND currency = :c AND status = 'SUCCEEDED' AND payout_status IS NULL ORDER BY paid_at LIMIT 100""")
				.param("app", appId).param("c", cur).query(UUID.class).list();
			List<UUID> payouts = new ArrayList<>();
			for (UUID paymentId : due) {
				UUID payout = tx.execute(st -> create(paymentId, target));
				if (payout != null) {
					payouts.add(payout);
				}
			}
			for (UUID payout : payouts) {
				send(payout);
				started++;
			}
		}
		return started;
	}

	private static String truncate(String s) {
		return s == null ? null : s.length() <= 300 ? s : s.substring(0, 300);
	}

}
