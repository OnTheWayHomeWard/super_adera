package app.adera.payment.payout;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import app.adera.payment.common.ApiException;
import app.adera.payment.common.Cursor;
import app.adera.payment.common.Fields;
import app.adera.payment.ledger.AccountKind;
import app.adera.payment.settings.PaymentSettings;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read models over payments and the ledger: balances, transaction lists, statements (JSON and CSV), the staff overview. */
@Service
public class MoneyQueries {

	public static final Set<String> PAYMENT_STATUSES = Set.of("CREATED", "REQUIRES_ACTION", "PROCESSING", "SUCCEEDED", "FAILED", "EXPIRED");

	/** Filters of a payment list. {@code apps} = the apps the caller may see (null = all, for staff). */
	public record TxFilter(Collection<UUID> apps, UUID appId, String currency, String status, Instant from, Instant to, String q) {
	}

	public record TxPage(List<Map<String, Object>> items, String nextCursor) {
	}

	/** A payment with its automatic payout (payout_* columns; NULL when it has none). */
	static final String PAYMENT_WITH_PAYOUT = """
			SELECT payment.*, w.payout_state, w.payout_reference, w.payout_provider, w.payout_failure, w.payout_paid_at, w.payout_amount
			FROM payment LEFT JOIN LATERAL (SELECT status AS payout_state, reference AS payout_reference, provider AS payout_provider,
			  failure_reason AS payout_failure, paid_at AS payout_paid_at, amount AS payout_amount FROM withdrawal WHERE id = payment.payout_id) w ON TRUE""";

	private final JdbcClient jdbc;
	private final Clock clock;

	public MoneyQueries(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	// ---- balances --------------------------------------------------------------------------------------------------------

	/** One row per (app, currency) that has money or payments, for these apps. */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> balanceRows(Collection<UUID> apps) {
		if (apps != null && apps.isEmpty()) {
			return List.of();
		}
		String appFilter = apps == null ? "" : " AND app_id IN (:apps)";
		Map<String, Map<String, Object>> rows = new TreeMap<>();
		var ledgerQuery = jdbc.sql("SELECT app_id, currency, kind, balance FROM ledger_account WHERE app_id IS NOT NULL" + appFilter);
		if (apps != null) {
			ledgerQuery = ledgerQuery.param("apps", apps);
		}
		ledgerQuery.query((rs, n) -> {
			Map<String, Object> row = row(rows, rs.getObject("app_id", UUID.class), rs.getString("currency"));
			String field = switch (AccountKind.valueOf(rs.getString("kind"))) {
				case APP_PENDING -> "pending";
				case APP_AVAILABLE -> "available";
				case APP_RESERVED -> "reserved";
				default -> "lifetimePaidOut";
			};
			row.put(field, rs.getLong("balance"));
			return null;
		}).list();
		var paymentQuery = jdbc.sql("""
				SELECT app_id, currency, COALESCE(SUM(amount), 0) AS gross, COALESCE(SUM(fee), 0) AS fees, COALESCE(SUM(net), 0) AS net,
				  MIN(available_at) FILTER (WHERE released_at IS NULL) AS next_release
				FROM payment WHERE status = 'SUCCEEDED'""" + appFilter + " GROUP BY app_id, currency");
		if (apps != null) {
			paymentQuery = paymentQuery.param("apps", apps);
		}
		paymentQuery.query((rs, n) -> {
			Map<String, Object> row = row(rows, rs.getObject("app_id", UUID.class), rs.getString("currency"));
			row.put("lifetimeGross", rs.getLong("gross"));
			row.put("lifetimeFees", rs.getLong("fees"));
			row.put("lifetimeNet", rs.getLong("net"));
			row.put("nextReleaseAt", PayoutAccountService.instant(rs, "next_release"));
			return null;
		}).list();
		return new ArrayList<>(rows.values());
	}

	private static Map<String, Object> row(Map<String, Map<String, Object>> rows, UUID appId, String currency) {
		return rows.computeIfAbsent(appId + "/" + currency, k -> {
			Map<String, Object> r = new LinkedHashMap<>();
			r.put("appId", appId);
			r.put("currency", currency);
			r.put("pending", 0L);
			r.put("available", 0L);
			r.put("reserved", 0L);
			r.put("lifetimeGross", 0L);
			r.put("lifetimeFees", 0L);
			r.put("lifetimeNet", 0L);
			r.put("lifetimePaidOut", 0L);
			r.put("nextReleaseAt", null);
			return r;
		});
	}

	/** Sums rows per currency (USD is never added to ETB). */
	public static List<Map<String, Object>> totals(List<Map<String, Object>> rows) {
		Map<String, Map<String, Object>> byCurrency = new TreeMap<>();
		for (Map<String, Object> r : rows) {
			Map<String, Object> t = byCurrency.computeIfAbsent((String) r.get("currency"), c -> {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("currency", c);
				for (String k : List.of("pending", "available", "reserved", "lifetimeGross", "lifetimeFees", "lifetimeNet", "lifetimePaidOut")) {
					m.put(k, 0L);
				}
				m.put("nextReleaseAt", null);
				return m;
			});
			for (String k : List.of("pending", "available", "reserved", "lifetimeGross", "lifetimeFees", "lifetimeNet", "lifetimePaidOut")) {
				t.put(k, (Long) t.get(k) + (Long) r.get(k));
			}
			Instant next = (Instant) r.get("nextReleaseAt");
			if (next != null && (t.get("nextReleaseAt") == null || next.isBefore((Instant) t.get("nextReleaseAt")))) {
				t.put("nextReleaseAt", next);
			}
		}
		return new ArrayList<>(byCurrency.values());
	}

	/** Payments that succeeded this calendar month (UTC): a count, and gross / fees / net per currency. */
	@Transactional(readOnly = true)
	public Map<String, Object> thisMonth(Collection<UUID> apps) {
		Map<String, Object> out = new LinkedHashMap<>();
		Map<String, Long> gross = new TreeMap<>();
		Map<String, Long> fees = new TreeMap<>();
		Map<String, Long> net = new TreeMap<>();
		long[] count = { 0 };
		if (apps == null || !apps.isEmpty()) {
			Instant start = LocalDate.now(clock.withZone(ZoneOffset.UTC)).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant();
			var q = jdbc.sql("SELECT currency, count(*) AS n, SUM(amount) AS g, SUM(fee) AS f, SUM(net) AS nt FROM payment WHERE status = 'SUCCEEDED' AND paid_at >= :start"
					+ (apps == null ? "" : " AND app_id IN (:apps)") + " GROUP BY currency").param("start", Timestamp.from(start));
			if (apps != null) {
				q = q.param("apps", apps);
			}
			q.query((rs, n) -> {
				count[0] += rs.getLong("n");
				gross.put(rs.getString("currency"), rs.getLong("g"));
				fees.put(rs.getString("currency"), rs.getLong("f"));
				net.put(rs.getString("currency"), rs.getLong("nt"));
				return null;
			}).list();
		}
		out.put("count", count[0]);
		out.put("gross", gross);
		out.put("fees", fees);
		out.put("net", net);
		return out;
	}

	public static Map<String, Object> summary(List<Map<String, Object>> rows, Map<String, Object> thisMonth, PaymentSettings settings) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("apps", rows);
		out.put("totals", totals(rows));
		out.put("thisMonth", thisMonth);
		out.put("minWithdrawalMinor", settings.minWithdrawalMinor());
		out.put("holdDays", settings.holdDays());
		Map<String, Boolean> auto = new LinkedHashMap<>();
		for (String c : List.of("USD", "ETB")) {
			auto.put(c, settings.autoPayout(c));
		}
		out.put("autoPayout", auto);
		return out;
	}

	// ---- transactions ----------------------------------------------------------------------------------------------------

	public static TxFilter filter(Collection<UUID> apps, UUID appId, String currency, String status, String from, String to, String q) {
		Map<String, String> errors = new LinkedHashMap<>();
		String cur = null;
		if (currency != null && !currency.isBlank()) {
			cur = Fields.currency(currency);
			if (cur == null) {
				errors.put("currency", "USD or ETB");
			}
		}
		String st = null;
		if (status != null && !status.isBlank()) {
			st = status.trim().toUpperCase();
			if (!PAYMENT_STATUSES.contains(st)) {
				errors.put("status", "one of " + String.join(", ", new java.util.TreeSet<>(PAYMENT_STATUSES)));
			}
		}
		Instant f = time(from, "from", errors, false);
		Instant t = time(to, "to", errors, true);
		String query = q == null || q.isBlank() ? null : q.trim();
		if (query != null && query.length() > 100) {
			errors.put("q", "at most 100 characters");
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		return new TxFilter(apps, appId, cur, st, f, t, query);
	}

	/** ISO instant, or a date (from = its start, to = the end of that day, UTC). */
	static Instant time(String value, String field, Map<String, String> errors, boolean endOfDay) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return Instant.parse(value.trim());
		}
		catch (DateTimeParseException e) {
			try {
				LocalDate d = LocalDate.parse(value.trim());
				return (endOfDay ? d.plusDays(1) : d).atStartOfDay(ZoneOffset.UTC).toInstant();
			}
			catch (DateTimeParseException e2) {
				errors.put(field, "an ISO date (2026-12-01) or instant (2026-12-01T10:00:00Z)");
				return null;
			}
		}
	}

	@Transactional(readOnly = true)
	public TxPage transactions(TxFilter f, String cursor, int limit, boolean staff) {
		if (f.apps() != null && f.apps().isEmpty()) {
			return new TxPage(List.of(), null);
		}
		Cursor c = Cursor.decode(cursor);
		int size = Math.max(1, Math.min(limit, 200));
		List<Map<String, Object>> rows = query(f, c, size + 1, staff);
		String next = null;
		if (rows.size() > size) {
			rows = new ArrayList<>(rows.subList(0, size));
			Map<String, Object> last = rows.get(rows.size() - 1);
			next = new Cursor((Instant) last.get("createdAt"), (UUID) last.get("paymentId")).encode();
		}
		return new TxPage(rows, next);
	}

	/** Up to {@code max} rows for a CSV download (newest first). */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> transactionsForExport(TxFilter f, int max) {
		if (f.apps() != null && f.apps().isEmpty()) {
			return List.of();
		}
		return query(f, null, max, false);
	}

	private List<Map<String, Object>> query(TxFilter f, Cursor c, int limit, boolean staff) {
		StringBuilder sql = new StringBuilder(PAYMENT_WITH_PAYOUT + " WHERE 1 = 1");
		Map<String, Object> params = new LinkedHashMap<>();
		if (f.apps() != null) {
			sql.append(" AND app_id IN (:apps)");
			params.put("apps", f.apps());
		}
		if (f.appId() != null) {
			sql.append(" AND app_id = :app");
			params.put("app", f.appId());
		}
		if (f.currency() != null) {
			sql.append(" AND currency = :cur");
			params.put("cur", f.currency());
		}
		if (f.status() != null) {
			sql.append(" AND status = :st");
			params.put("st", f.status());
		}
		if (f.from() != null) {
			sql.append(" AND created_at >= :from");
			params.put("from", Timestamp.from(f.from()));
		}
		if (f.to() != null) {
			sql.append(" AND created_at < :to");
			params.put("to", Timestamp.from(f.to()));
		}
		if (f.q() != null) {
			sql.append(" AND (order_ref ILIKE :q ESCAPE '\\' OR CAST(id AS text) LIKE :qid)");
			params.put("q", "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
			params.put("qid", f.q().toLowerCase() + "%");
		}
		if (c != null) {
			sql.append(" AND (created_at, id) < (:cat, :cid)");
			params.put("cat", Timestamp.from(c.at()));
			params.put("cid", c.id());
		}
		sql.append(" ORDER BY created_at DESC, id DESC LIMIT :lim");
		params.put("lim", limit);
		var stmt = jdbc.sql(sql.toString());
		for (Map.Entry<String, Object> p : params.entrySet()) {
			stmt = stmt.param(p.getKey(), p.getValue());
		}
		return stmt.query((rs, n) -> transaction(rs, staff)).list();
	}

	@Transactional(readOnly = true)
	public Map<String, Object> transaction(UUID paymentId, Collection<UUID> apps, boolean staff) {
		Map<String, Object> tx = jdbc.sql(PAYMENT_WITH_PAYOUT + " WHERE id = :id").param("id", paymentId).query((rs, n) -> transaction(rs, staff)).optional()
			.orElseThrow(ApiException::notFound);
		if (apps != null && !apps.contains((UUID) tx.get("appId"))) {
			throw ApiException.notFound();
		}
		tx.put("timeline", timeline(tx));
		tx.put("ledger", jdbc.sql("""
				SELECT j.kind, j.created_at, a.kind AS account, e.direction, e.amount FROM ledger_journal j
				JOIN ledger_entry e ON e.journal_id = j.id JOIN ledger_account a ON a.id = e.account_id
				WHERE j.payment_id = :id OR j.withdrawal_id = CAST(:payout AS uuid) ORDER BY e.id""").param("id", paymentId)
			.param("payout", tx.get("withdrawalId")).query((rs, n) -> {
			Map<String, Object> line = new LinkedHashMap<>();
			line.put("journal", rs.getString("kind"));
			line.put("at", PayoutAccountService.instant(rs, "created_at"));
			line.put("account", rs.getString("account"));
			line.put("direction", rs.getString("direction"));
			line.put("amount", rs.getLong("amount"));
			return line;
		}).list());
		return tx;
	}

	private static List<Map<String, Object>> timeline(Map<String, Object> tx) {
		List<Map<String, Object>> events = new ArrayList<>();
		events.add(event("CREATED", tx.get("createdAt")));
		String status = (String) tx.get("status");
		if ("SUCCEEDED".equals(status)) {
			events.add(event("SUCCEEDED", tx.get("paidAt")));
			if (tx.get("releasedAt") != null) {
				events.add(event("AVAILABLE", tx.get("releasedAt")));
			}
			else {
				events.add(event("AVAILABLE_FROM", tx.get("availableAt")));
			}
			@SuppressWarnings("unchecked")
			Map<String, Object> payout = (Map<String, Object>) tx.get("payout");
			if (payout != null) {
				Map<String, Object> e = event("PAYOUT_" + payout.get("status"), "PAID".equals(payout.get("status")) ? payout.get("paidAt") : null);
				e.put("reference", payout.get("reference"));
				events.add(e);
			}
		}
		else if (!"CREATED".equals(status)) {
			events.add(event(status, tx.get("updatedAt")));
		}
		return events;
	}

	private static Map<String, Object> event(String type, Object at) {
		Map<String, Object> e = new LinkedHashMap<>();
		e.put("type", type);
		e.put("at", at);
		return e;
	}

	private static Map<String, Object> transaction(ResultSet rs, boolean staff) throws SQLException {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("paymentId", rs.getObject("id", UUID.class));
		out.put("appId", rs.getObject("app_id", UUID.class));
		out.put("orderRef", rs.getString("order_ref"));
		out.put("method", rs.getString("method"));
		out.put("cardBrand", rs.getString("card_brand"));
		out.put("cardLast4", rs.getString("card_last4"));
		out.put("currency", rs.getString("currency"));
		out.put("amount", rs.getLong("amount"));
		out.put("feeBps", rs.getInt("fee_bps"));
		out.put("fee", (Long) rs.getObject("fee", Long.class));
		out.put("net", (Long) rs.getObject("net", Long.class));
		out.put("status", rs.getString("status"));
		out.put("failureCode", rs.getString("failure_code"));
		out.put("createdAt", PayoutAccountService.instant(rs, "created_at"));
		out.put("paidAt", PayoutAccountService.instant(rs, "paid_at"));
		out.put("availableAt", PayoutAccountService.instant(rs, "available_at"));
		out.put("releasedAt", PayoutAccountService.instant(rs, "released_at"));
		out.put("updatedAt", PayoutAccountService.instant(rs, "updated_at"));
		// the automatic payout of this payment's net: "Transferred to Stripe tr_..." (USD), paid to the bank (ETB), or why not yet
		UUID payoutId = rs.getObject("payout_id", UUID.class);
		out.put("withdrawalId", payoutId);
		String payoutStatus = rs.getString("payout_state");
		out.put("payoutStatus", payoutStatus != null ? payoutStatus : "NONE".equals(rs.getString("payout_status")) ? "WITHDRAWN_BY_HAND" : null);
		if (payoutId != null) {
			Map<String, Object> payout = new LinkedHashMap<>();
			payout.put("id", payoutId);
			payout.put("status", payoutStatus);
			payout.put("provider", rs.getString("payout_provider"));
			payout.put("amount", rs.getObject("payout_amount", Long.class));
			payout.put("reference", rs.getString("payout_reference"));
			payout.put("paidAt", PayoutAccountService.instant(rs, "payout_paid_at"));
			payout.put("failureReason", rs.getString("payout_failure"));
			payout.put("transferred", "PAID".equals(payoutStatus) && "stripe".equals(rs.getString("payout_provider")));
			out.put("payout", payout);
		}
		else {
			out.put("payout", null);
		}
		out.put("userAlias", rs.getString("user_alias"));
		if (staff) {
			out.put("userId", rs.getObject("user_id", UUID.class));
							out.put("providerIntentId", rs.getString("provider_intent_id"));
				out.put("providerChargeId", rs.getString("provider_charge_id"));
			out.put("environment", rs.getString("environment"));
			out.put("failureMessage", rs.getString("failure_message"));
		}
		return out;
	}

	public static final List<String> TX_CSV_HEADER = List.of("paymentId", "appId", "orderRef", "status", "currency", "amount", "fee", "net", "method",
			"cardBrand", "cardLast4", "createdAt", "paidAt", "availableAt", "payoutStatus", "payoutReference");

	public static List<Object> csvRow(Map<String, Object> tx) {
		List<Object> row = new ArrayList<>();
		row.add(tx.get("paymentId"));
		row.add(tx.get("appId"));
		row.add(tx.get("orderRef"));
		row.add(tx.get("status"));
		row.add(tx.get("currency"));
		row.add(app.adera.payment.common.Csv.money((Long) tx.get("amount")));
		row.add(app.adera.payment.common.Csv.money((Long) tx.get("fee")));
		row.add(app.adera.payment.common.Csv.money((Long) tx.get("net")));
		row.add(tx.get("method"));
		row.add(tx.get("cardBrand"));
		row.add(tx.get("cardLast4"));
		row.add(tx.get("createdAt"));
		row.add(tx.get("paidAt"));
		row.add(tx.get("availableAt"));
		row.add(tx.get("payoutStatus"));
		@SuppressWarnings("unchecked")
		Map<String, Object> payout = (Map<String, Object>) tx.get("payout");
		row.add(payout == null ? null : payout.get("reference"));
		return row;
	}

	// ---- statement -------------------------------------------------------------------------------------------------------

	/**
	 * The app's ledger for one currency between two times, one line per journal: what changed on each of the app's accounts and
	 * the running balances after it, with the opening and closing balances.
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> statement(UUID appId, String currency, Instant from, Instant to) {
		Map<AccountKind, Long> running = new EnumMap<>(AccountKind.class);
		for (AccountKind k : List.of(AccountKind.APP_PENDING, AccountKind.APP_AVAILABLE, AccountKind.APP_RESERVED, AccountKind.APP_PAID_OUT)) {
			running.put(k, 0L);
		}
		if (from != null) {
			jdbc.sql("""
					SELECT DISTINCT ON (a.kind) a.kind, e.balance_after FROM ledger_entry e JOIN ledger_account a ON a.id = e.account_id
					WHERE a.app_id = :app AND a.currency = :cur AND e.created_at < :from ORDER BY a.kind, e.id DESC""")
				.param("app", appId).param("cur", currency).param("from", Timestamp.from(from))
				.query((rs, n) -> running.put(AccountKind.valueOf(rs.getString("kind")), rs.getLong("balance_after"))).list();
		}
		Map<String, Object> opening = balances(running);
		List<Map<String, Object>> lines = new ArrayList<>();
		Map<UUID, Map<String, Object>> byJournal = new LinkedHashMap<>();
		jdbc.sql("""
				SELECT j.id AS journal_id, j.kind AS journal_kind, j.payment_id, j.withdrawal_id, j.memo, j.created_at, a.kind AS account, e.direction,
				  e.amount, e.balance_after, p.order_ref
				FROM ledger_entry e JOIN ledger_account a ON a.id = e.account_id JOIN ledger_journal j ON j.id = e.journal_id
				LEFT JOIN payment p ON p.id = j.payment_id
				WHERE a.app_id = :app AND a.currency = :cur AND (CAST(:from AS timestamptz) IS NULL OR e.created_at >= :from)
				  AND (CAST(:to AS timestamptz) IS NULL OR e.created_at < :to)
				ORDER BY e.id""")
			.param("app", appId).param("cur", currency).param("from", from == null ? null : Timestamp.from(from)).param("to", to == null ? null : Timestamp.from(to))
			.query((rs, n) -> {
				UUID journal = rs.getObject("journal_id", UUID.class);
				Map<String, Object> line = byJournal.computeIfAbsent(journal, j -> {
					Map<String, Object> l = new LinkedHashMap<>();
					try {
						l.put("at", PayoutAccountService.instant(rs, "created_at"));
						l.put("kind", rs.getString("journal_kind"));
						l.put("paymentId", rs.getObject("payment_id", UUID.class));
						l.put("orderRef", rs.getString("order_ref"));
						l.put("withdrawalId", rs.getObject("withdrawal_id", UUID.class));
						l.put("memo", rs.getString("memo"));
					}
					catch (SQLException e) {
						throw new IllegalStateException(e);
					}
					l.put("changes", new LinkedHashMap<String, Long>());
					lines.add(l);
					return l;
				});
				AccountKind kind = AccountKind.valueOf(rs.getString("account"));
				long signed = rs.getString("direction").charAt(0) == kind.normalSide() ? rs.getLong("amount") : -rs.getLong("amount");
				@SuppressWarnings("unchecked")
				Map<String, Long> changes = (Map<String, Long>) line.get("changes");
				changes.merge(label(kind), signed, Long::sum);
				running.put(kind, rs.getLong("balance_after"));
				line.put("balances", balances(running));
				return null;
			}).list();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("appId", appId);
		out.put("currency", currency);
		out.put("from", from);
		out.put("to", to);
		out.put("opening", opening);
		out.put("lines", lines);
		out.put("closing", balances(running));
		return out;
	}

	private static Map<String, Object> balances(Map<AccountKind, Long> running) {
		Map<String, Object> b = new LinkedHashMap<>();
		b.put("pending", running.get(AccountKind.APP_PENDING));
		b.put("available", running.get(AccountKind.APP_AVAILABLE));
		b.put("reserved", running.get(AccountKind.APP_RESERVED));
		b.put("paidOut", running.get(AccountKind.APP_PAID_OUT));
		b.put("total", running.get(AccountKind.APP_PENDING) + running.get(AccountKind.APP_AVAILABLE) + running.get(AccountKind.APP_RESERVED));
		return b;
	}

	private static String label(AccountKind kind) {
		return switch (kind) {
			case APP_PENDING -> "pending";
			case APP_AVAILABLE -> "available";
			case APP_RESERVED -> "reserved";
			case APP_PAID_OUT -> "paidOut";
			default -> kind.name();
		};
	}

	public static final List<String> STATEMENT_CSV_HEADER = List.of("at", "kind", "paymentId", "orderRef", "withdrawalId", "memo", "pendingChange",
			"availableChange", "reservedChange", "paidOutChange", "pending", "available", "reserved", "paidOut", "total");

	@SuppressWarnings("unchecked")
	public static List<Object> statementCsvRow(Map<String, Object> line) {
		Map<String, Long> ch = (Map<String, Long>) line.get("changes");
		Map<String, Object> b = (Map<String, Object>) line.get("balances");
		List<Object> row = new ArrayList<>();
		row.add(line.get("at"));
		row.add(line.get("kind"));
		row.add(line.get("paymentId"));
		row.add(line.get("orderRef"));
		row.add(line.get("withdrawalId"));
		row.add(line.get("memo"));
		for (String k : List.of("pending", "available", "reserved", "paidOut")) {
			row.add(app.adera.payment.common.Csv.money(ch.getOrDefault(k, 0L)));
		}
		for (String k : List.of("pending", "available", "reserved", "paidOut", "total")) {
			row.add(app.adera.payment.common.Csv.money((Long) b.get(k)));
		}
		return row;
	}

	// ---- one app (staff) -------------------------------------------------------------------------------------------------

	/** One app's balances per currency, in the staff shape (paidOut, not lifetimePaidOut; no appId). */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> appBalances(UUID appId) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, Object> r : balanceRows(List.of(appId))) {
			Map<String, Object> b = new LinkedHashMap<>();
			b.put("currency", r.get("currency"));
			b.put("pending", r.get("pending"));
			b.put("available", r.get("available"));
			b.put("reserved", r.get("reserved"));
			b.put("paidOut", r.get("lifetimePaidOut"));
			b.put("lifetimeGross", r.get("lifetimeGross"));
			b.put("lifetimeFees", r.get("lifetimeFees"));
			b.put("lifetimeNet", r.get("lifetimeNet"));
			b.put("nextReleaseAt", r.get("nextReleaseAt"));
			out.add(b);
		}
		return out;
	}

	/** How many payments the app has: all, succeeded, failed (FAILED or EXPIRED). */
	@Transactional(readOnly = true)
	public Map<String, Object> appCounts(UUID appId) {
		return jdbc.sql("""
				SELECT count(*) AS n, count(*) FILTER (WHERE status = 'SUCCEEDED') AS ok, count(*) FILTER (WHERE status IN ('FAILED', 'EXPIRED')) AS bad
				FROM payment WHERE app_id = :app""").param("app", appId).query((rs, n) -> {
			Map<String, Object> c = new LinkedHashMap<>();
			c.put("payments", rs.getLong("n"));
			c.put("succeeded", rs.getLong("ok"));
			c.put("failed", rs.getLong("bad"));
			return c;
		}).single();
	}

	// ---- staff overview --------------------------------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public Map<String, Object> overview() {
		List<Map<String, Object>> rows = balanceRows(null);
		List<Map<String, Object>> totals = totals(rows);
		Map<String, Long> fees = new TreeMap<>();
		Map<String, Long> clearing = new TreeMap<>();
		jdbc.sql("SELECT currency, kind, balance FROM ledger_account WHERE app_id IS NULL").query((rs, n) -> {
			(AccountKind.ADERA_FEES.name().equals(rs.getString("kind")) ? fees : clearing).put(rs.getString("currency"), rs.getLong("balance"));
			return null;
		}).list();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("totals", totals);
		out.put("aderaFees", fees);
		out.put("providerClearing", clearing);
		out.put("apps", rows);
		out.put("thisMonth", thisMonth(null));
		// the payouts queue: what needs staff (PENDING_MANUAL to pay by hand, FAILED to look at, REQUESTED manual withdrawals)
		Map<String, Long> payouts = new LinkedHashMap<>();
		for (String k : List.of("autoPending", "autoPendingManual", "autoFailed", "manualRequested", "manualApproved")) {
			payouts.put(k, 0L);
		}
		jdbc.sql("""
				SELECT kind, status, count(*) AS n FROM withdrawal WHERE status IN ('PENDING', 'PENDING_MANUAL', 'FAILED', 'REQUESTED', 'APPROVED')
				GROUP BY kind, status""").query((rs, n) -> {
			String key = switch (rs.getString("kind") + "/" + rs.getString("status")) {
				case "AUTO/PENDING" -> "autoPending";
				case "AUTO/PENDING_MANUAL" -> "autoPendingManual";
				case "AUTO/FAILED" -> "autoFailed";
				case "MANUAL/REQUESTED" -> "manualRequested";
				case "MANUAL/APPROVED" -> "manualApproved";
				default -> null;
			};
			if (key != null) {
				payouts.put(key, rs.getLong("n"));
			}
			return null;
		}).list();
		out.put("payouts", payouts);
		return out;
	}

}
