package app.adera.payment.settings;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.clients.AuditClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Fields;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The single row of payment settings. Read fresh on every use (one indexed row): a kill switch bites at once. */
@Service
public class SettingsService {

	static final Set<String> FIELDS = Set.of("stripeEnabled", "paymentsKillAll", "holdDays", "feeBps", "minWithdrawalMinor", "autoPayout");
	static final Set<String> METHODS = Set.of("card");

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final AuditClient audit;
	private final Clock clock;

	public SettingsService(JdbcClient jdbc, JsonMapper json, AuditClient audit, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.audit = audit;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public PaymentSettings get() {
		return jdbc.sql("""
				SELECT stripe_enabled, payments_kill_all, hold_days, fee_bps::text AS fee, min_withdrawal_minor::text AS minw, auto_payout::text AS auto,
				  updated_by, updated_at
				FROM payment_settings WHERE id = 1""")
			.query((rs, n) -> new PaymentSettings(rs.getBoolean("stripe_enabled"), rs.getBoolean("payments_kill_all"), rs.getInt("hold_days"),
					json.readValue(rs.getString("fee"), new TypeReference<Map<String, Map<String, Integer>>>() {
					}), json.readValue(rs.getString("minw"), new TypeReference<Map<String, Long>>() {
					}), json.readValue(rs.getString("auto"), new TypeReference<Map<String, Boolean>>() {
					}), rs.getObject("updated_by", java.util.UUID.class), rs.getTimestamp("updated_at").toInstant()))
			.single();
	}

	/**
	 * MERGE: omitted fields keep their value. ADMIN may change everything except the global kill switch, which needs SUPER_ADMIN.
	 * Fee maps are merged per currency and method.
	 */
	@Transactional
	public PaymentSettings update(Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		PaymentSettings current = get();
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, FIELDS, errors);
		boolean stripe = current.stripeEnabled();
		if (body.containsKey("stripeEnabled")) {
			if (body.get("stripeEnabled") instanceof Boolean b) {
				stripe = b;
			}
			else {
				errors.put("stripeEnabled", "must be true or false");
			}
		}
		boolean kill = current.paymentsKillAll();
		if (body.containsKey("paymentsKillAll")) {
			if (body.get("paymentsKillAll") instanceof Boolean b) {
				if (b != kill && actor.role() != StaffRole.SUPER_ADMIN) {
					throw new ApiException(403, "insufficient_role", Map.of("fields", Map.of("paymentsKillAll", "only a SUPER_ADMIN may change the kill switch")));
				}
				kill = b;
			}
			else {
				errors.put("paymentsKillAll", "must be true or false");
			}
		}
		int hold = current.holdDays();
		if (body.containsKey("holdDays")) {
			Long h = Fields.longValue(body.get("holdDays"));
			if (h == null || h < 0 || h > 90) {
				errors.put("holdDays", "must be a whole number of days from 0 to 90");
			}
			else {
				hold = h.intValue();
			}
		}
		Map<String, Map<String, Integer>> fees = new LinkedHashMap<>();
		current.feeBps().forEach((c, m) -> fees.put(c, new LinkedHashMap<>(m)));
		if (body.containsKey("feeBps")) {
			readFeeBps(body.get("feeBps"), errors).forEach((c, m) -> fees.computeIfAbsent(c, k -> new LinkedHashMap<>()).putAll(m));
		}
		Map<String, Long> mins = new LinkedHashMap<>(current.minWithdrawalMinor());
		if (body.containsKey("minWithdrawalMinor")) {
			if (body.get("minWithdrawalMinor") instanceof Map<?, ?> m) {
				m.forEach((c, v) -> {
					String currency = Fields.currency(c);
					Long amount = Fields.longValue(v);
					if (currency == null || amount == null || amount < 1 || amount > 100_000_000L) {
						errors.put("minWithdrawalMinor", "must look like {\"USD\": 2000, \"ETB\": 50000} (minor units, at least 1)");
					}
					else {
						mins.put(currency, amount);
					}
				});
			}
			else {
				errors.put("minWithdrawalMinor", "must be an object");
			}
		}
		Map<String, Boolean> auto = new LinkedHashMap<>();
		for (String c : List.of("USD", "ETB")) {
			auto.put(c, current.autoPayout(c));
		}
		if (body.containsKey("autoPayout")) {
			if (body.get("autoPayout") instanceof Map<?, ?> m && !m.isEmpty()) {
				m.forEach((c, v) -> {
					String currency = Fields.currency(c);
					if (currency == null || !(v instanceof Boolean on)) {
						errors.put("autoPayout", "must look like {\"USD\": true, \"ETB\": false}");
					}
					else {
						auto.put(currency, on);
					}
				});
			}
			else {
				errors.put("autoPayout", "must look like {\"USD\": true, \"ETB\": false}");
			}
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		jdbc.sql("""
				UPDATE payment_settings SET stripe_enabled = :s, payments_kill_all = :k, hold_days = :h, fee_bps = CAST(:f AS jsonb),
				  min_withdrawal_minor = CAST(:m AS jsonb), auto_payout = CAST(:a AS jsonb), updated_by = :by, updated_at = :now WHERE id = 1""")
			.param("s", stripe).param("k", kill).param("h", hold).param("f", json.writeValueAsString(fees)).param("m", json.writeValueAsString(mins))
			.param("a", json.writeValueAsString(auto)).param("by", actor.id()).param("now", Timestamp.from(clock.instant())).update();
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("before", view(current));
		PaymentSettings updated = get();
		meta.put("after", view(updated));
		audit.record(actor.id().toString(), actor.role().name(), "payment_settings.set", "payment_settings", "1", meta, actor.ip());
		return updated;
	}

	/**
	 * A fee map from a request body, {"USD": {"card": 500}}: currencies USD/ETB, methods {@link #METHODS}, basis points 0 to 5000
	 * (0 to 50%). Problems go to {@code errors} under "feeBps"; the valid entries are returned.
	 */
	public static Map<String, Map<String, Integer>> readFeeBps(Object raw, Map<String, String> errors) {
		Map<String, Map<String, Integer>> out = new LinkedHashMap<>();
		if (!(raw instanceof Map<?, ?> m)) {
			errors.put("feeBps", "must be an object");
			return out;
		}
		m.forEach((c, byMethod) -> {
			String currency = Fields.currency(c);
			if (currency == null || !(byMethod instanceof Map<?, ?> bm)) {
				errors.put("feeBps", "must look like {\"USD\": {\"card\": 500}, \"ETB\": {\"card\": 500}}");
				return;
			}
			bm.forEach((method, bps) -> {
				Long v = Fields.longValue(bps);
				if (!METHODS.contains(String.valueOf(method)) || v == null || v < 0 || v > 5000) {
					errors.put("feeBps", "method must be card and basis points 0 to 5000 (500 = 5%)");
				}
				else {
					out.computeIfAbsent(currency, k -> new LinkedHashMap<>()).put(String.valueOf(method), v.intValue());
				}
			});
		});
		return out;
	}

	public static Map<String, Object> view(PaymentSettings s) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("stripeEnabled", s.stripeEnabled());
		out.put("paymentsKillAll", s.paymentsKillAll());
		out.put("holdDays", s.holdDays());
		out.put("feeBps", s.feeBps());
		out.put("minWithdrawalMinor", s.minWithdrawalMinor());
		Map<String, Boolean> auto = new LinkedHashMap<>();
		for (String c : List.of("USD", "ETB")) {
			auto.put(c, s.autoPayout(c));
		}
		out.put("autoPayout", auto);
		out.put("updatedBy", s.updatedBy());
		out.put("updatedAt", s.updatedAt());
		return out;
	}

}
