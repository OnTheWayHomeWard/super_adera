package app.adera.payment.ledger;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.common.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The double-entry ledger. Every movement of money is one journal whose entries balance (debits = credits, one currency); journals
 * and entries are append-only (database triggers refuse UPDATE/DELETE and an unbalanced journal at commit). Account balances are
 * kept next to the entries in the same transaction, under a row lock on the app's accounts for that currency, so two withdrawals
 * can never spend the same money; a CHECK keeps app balances from going below zero even if code were wrong.
 *
 * <pre>
 * payment succeeded   D PROVIDER_CLEARING gross   C APP_PENDING net   C ADERA_FEES fee
 * hold released       D APP_PENDING net           C APP_AVAILABLE net
 * withdrawal request  D APP_AVAILABLE x           C APP_RESERVED x
 * reject/cancel/fail  D APP_RESERVED x            C APP_AVAILABLE x
 * withdrawal paid     D APP_RESERVED x            C APP_PAID_OUT x
 * </pre>
 * An automatic payout uses the same journals (memo "automatic payout"): its payment is released at once (no holding period),
 * its net reserved, then paid out, or returned to available when the provider refuses it.
 * Every method must run inside the caller's transaction.
 */
@Service
public class LedgerService {

	public record Line(AccountKind account, char direction, long amount) {

		public static Line debit(AccountKind account, long amount) {
			return new Line(account, 'D', amount);
		}

		public static Line credit(AccountKind account, long amount) {
			return new Line(account, 'C', amount);
		}

	}

	private final JdbcClient jdbc;
	private final Clock clock;

	public LedgerService(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** Creates the app's accounts for this currency if needed and locks them until the transaction ends. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Map<AccountKind, Long> lock(UUID appId, String currency) {
		for (AccountKind kind : AccountKind.values()) {
			if (kind.perApp()) {
				ensure(appId, currency, kind);
			}
		}
		Map<AccountKind, Long> balances = new EnumMap<>(AccountKind.class);
		jdbc.sql("SELECT kind, balance FROM ledger_account WHERE app_id = :app AND currency = :cur ORDER BY id FOR UPDATE")
			.param("app", appId).param("cur", currency)
			.query((rs, n) -> balances.put(AccountKind.valueOf(rs.getString("kind")), rs.getLong("balance"))).list();
		return balances;
	}

	/** The app's balances without locking (zero for accounts that do not exist yet). */
	@Transactional(readOnly = true)
	public Map<AccountKind, Long> balances(UUID appId, String currency) {
		Map<AccountKind, Long> balances = new EnumMap<>(AccountKind.class);
		for (AccountKind kind : AccountKind.values()) {
			if (kind.perApp()) {
				balances.put(kind, 0L);
			}
		}
		jdbc.sql("SELECT kind, balance FROM ledger_account WHERE app_id = :app AND currency = :cur").param("app", appId).param("cur", currency)
			.query((rs, n) -> balances.put(AccountKind.valueOf(rs.getString("kind")), rs.getLong("balance"))).list();
		return balances;
	}

	/**
	 * Posts one balanced journal. Lines with a zero amount are skipped. The app's accounts must already be locked by
	 * {@link #lock} in this transaction when the journal touches them.
	 *
	 * @throws ApiException 409 insufficient_funds when an app balance would go below zero
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public UUID post(String kind, UUID appId, String currency, UUID paymentId, UUID withdrawalId, String memo, UUID createdBy, List<Line> lines) {
		List<Line> real = new ArrayList<>();
		long debits = 0;
		long credits = 0;
		for (Line line : lines) {
			if (line.amount() < 0) {
				throw new IllegalArgumentException("ledger amounts are positive; use the other side");
			}
			if (line.amount() == 0) {
				continue;
			}
			if (line.account().perApp() && appId == null) {
				throw new IllegalArgumentException("an app account needs an app");
			}
			real.add(line);
			if (line.direction() == 'D') {
				debits += line.amount();
			}
			else {
				credits += line.amount();
			}
		}
		if (debits != credits || real.isEmpty()) {
			throw new IllegalArgumentException("journal does not balance: debits " + debits + " credits " + credits);
		}
		UUID journalId = UUID.randomUUID();
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.sql("""
				INSERT INTO ledger_journal (id, kind, app_id, currency, payment_id, withdrawal_id, memo, created_by, created_at)
				VALUES (:id, :kind, :app, :cur, :payment, :withdrawal, :memo, :by, :now)""")
			.param("id", journalId).param("kind", kind).param("app", appId).param("cur", currency).param("payment", paymentId)
			.param("withdrawal", withdrawalId).param("memo", memo).param("by", createdBy).param("now", now).update();
		for (Line line : real) {
			long accountId = ensure(line.account().perApp() ? appId : null, currency, line.account());
			long delta = line.direction() == line.account().normalSide() ? line.amount() : -line.amount();
			long after;
			try {
				after = jdbc.sql("UPDATE ledger_account SET balance = balance + :delta WHERE id = :id RETURNING balance")
					.param("delta", delta).param("id", accountId).query(Long.class).single();
			}
			catch (DataIntegrityViolationException e) {
				throw new ApiException(409, "insufficient_funds");
			}
			jdbc.sql("""
					INSERT INTO ledger_entry (journal_id, account_id, direction, amount, balance_after, created_at)
					VALUES (:j, :a, :d, :amount, :after, :now)""")
				.param("j", journalId).param("a", accountId).param("d", String.valueOf(line.direction())).param("amount", line.amount())
				.param("after", after).param("now", now).update();
		}
		return journalId;
	}

	// ---- the business movements ----------------------------------------------------------------------------------------

	@Transactional(propagation = Propagation.MANDATORY)
	public UUID paymentSucceeded(UUID paymentId, UUID appId, String currency, long gross, long fee, long net) {
		if (fee + net != gross) {
			throw new IllegalArgumentException("fee + net must equal gross");
		}
		lock(appId, currency);
		return post("PAYMENT_SUCCEEDED", appId, currency, paymentId, null, "card payment", null,
				List.of(Line.debit(AccountKind.PROVIDER_CLEARING, gross), Line.credit(AccountKind.APP_PENDING, net), Line.credit(AccountKind.ADERA_FEES, fee)));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public UUID holdReleased(UUID paymentId, UUID appId, String currency, long net) {
		return holdReleased(paymentId, appId, currency, net, "holding period over");
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public UUID holdReleased(UUID paymentId, UUID appId, String currency, long net, String memo) {
		lock(appId, currency);
		return post("HOLD_RELEASED", appId, currency, paymentId, null, memo, null,
				List.of(Line.debit(AccountKind.APP_PENDING, net), Line.credit(AccountKind.APP_AVAILABLE, net)));
	}

	/** The caller holds the lock (it checked the available balance under it). */
	@Transactional(propagation = Propagation.MANDATORY)
	public UUID reserve(UUID withdrawalId, UUID appId, String currency, long amount, UUID by) {
		return reserve(withdrawalId, appId, currency, amount, by, "withdrawal requested");
	}

	/** The caller holds the lock (it checked the available balance under it). */
	@Transactional(propagation = Propagation.MANDATORY)
	public UUID reserve(UUID withdrawalId, UUID appId, String currency, long amount, UUID by, String memo) {
		return post("WITHDRAWAL_RESERVED", appId, currency, null, withdrawalId, memo, by,
				List.of(Line.debit(AccountKind.APP_AVAILABLE, amount), Line.credit(AccountKind.APP_RESERVED, amount)));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public UUID returnReserved(UUID withdrawalId, UUID appId, String currency, long amount, UUID by, String memo) {
		lock(appId, currency);
		return post("WITHDRAWAL_RETURNED", appId, currency, null, withdrawalId, memo, by,
				List.of(Line.debit(AccountKind.APP_RESERVED, amount), Line.credit(AccountKind.APP_AVAILABLE, amount)));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public UUID paidOut(UUID withdrawalId, UUID appId, String currency, long amount, UUID by) {
		return paidOut(withdrawalId, appId, currency, amount, by, "withdrawal paid");
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public UUID paidOut(UUID withdrawalId, UUID appId, String currency, long amount, UUID by, String memo) {
		lock(appId, currency);
		return post("WITHDRAWAL_PAID", appId, currency, null, withdrawalId, memo, by,
				List.of(Line.debit(AccountKind.APP_RESERVED, amount), Line.credit(AccountKind.APP_PAID_OUT, amount)));
	}

	/**
	 * The ledger's own consistency: every journal balances, and every cached balance equals its entries. Empty = healthy.
	 */
	@Transactional(readOnly = true)
	public List<String> check() {
		List<String> problems = new ArrayList<>();
		jdbc.sql("""
				SELECT journal_id FROM ledger_entry GROUP BY journal_id
				HAVING SUM(CASE WHEN direction = 'D' THEN amount ELSE 0 END) <> SUM(CASE WHEN direction = 'C' THEN amount ELSE 0 END)""")
			.query((rs, n) -> problems.add("journal " + rs.getString(1) + " does not balance")).list();
		jdbc.sql("""
				SELECT a.id, a.kind, a.balance, COALESCE(SUM(CASE WHEN e.direction = a.normal_side THEN e.amount ELSE -e.amount END), 0) AS computed
				FROM ledger_account a LEFT JOIN ledger_entry e ON e.account_id = a.id
				GROUP BY a.id HAVING a.balance <> COALESCE(SUM(CASE WHEN e.direction = a.normal_side THEN e.amount ELSE -e.amount END), 0)""")
			.query((rs, n) -> problems.add("account " + rs.getLong("id") + " (" + rs.getString("kind") + ") balance " + rs.getLong("balance")
					+ " but entries say " + rs.getLong("computed"))).list();
		return problems;
	}

	private long ensure(UUID appId, String currency, AccountKind kind) {
		Long id = find(appId, currency, kind);
		if (id != null) {
			return id;
		}
		jdbc.sql("INSERT INTO ledger_account (app_id, currency, kind, normal_side) VALUES (:app, :cur, :kind, :side) ON CONFLICT DO NOTHING")
			.param("app", appId).param("cur", currency).param("kind", kind.name()).param("side", String.valueOf(kind.normalSide())).update();
		return find(appId, currency, kind);
	}

	private Long find(UUID appId, String currency, AccountKind kind) {
		return jdbc.sql("""
				SELECT id FROM ledger_account
				WHERE COALESCE(app_id, '00000000-0000-0000-0000-000000000000'::uuid) = COALESCE(CAST(:app AS uuid), '00000000-0000-0000-0000-000000000000'::uuid)
				  AND currency = :cur AND kind = :kind""")
			.param("app", appId).param("cur", currency).param("kind", kind.name()).query(Long.class).optional().orElse(null);
	}

}
