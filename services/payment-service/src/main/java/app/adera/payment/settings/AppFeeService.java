package app.adera.payment.settings;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.clients.AuditClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Fields;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One mini app's own fee (table app_fee), per currency and method. No row = the general fee of {@link PaymentSettings}. The
 * effective fee is what a new payment of the app gets (and keeps: it is frozen onto the payment when it is created).
 */
@Service
public class AppFeeService {

	private final JdbcClient jdbc;
	private final SettingsService settings;
	private final AuditClient audit;
	private final Clock clock;

	public AppFeeService(JdbcClient jdbc, SettingsService settings, AuditClient audit, Clock clock) {
		this.jdbc = jdbc;
		this.settings = settings;
		this.audit = audit;
		this.clock = clock;
	}

	/** The app's own fees (currency -> method -> basis points) (only the ones it has). */
	@Transactional(readOnly = true)
	public Map<String, Map<String, Integer>> overrides(UUID appId) {
		return overrides(List.of(appId)).getOrDefault(appId, new TreeMap<>());
	}

	/** Own fees of these apps (apps without one are left out). */
	@Transactional(readOnly = true)
	public Map<UUID, Map<String, Map<String, Integer>>> overrides(Collection<UUID> apps) {
		Map<UUID, Map<String, Map<String, Integer>>> out = new LinkedHashMap<>();
		if (apps.isEmpty()) {
			return out;
		}
		jdbc.sql("SELECT app_id, currency, method, fee_bps FROM app_fee WHERE app_id IN (:apps) ORDER BY currency, method").param("apps", apps)
			.query((rs, n) -> out.computeIfAbsent(rs.getObject("app_id", UUID.class), k -> new TreeMap<>())
				.computeIfAbsent(rs.getString("currency"), k -> new TreeMap<>()).put(rs.getString("method"), rs.getInt("fee_bps")))
			.list();
		return out;
	}

	/** The fee a new payment of this app gets: the app's own one, else the general one. */
	@Transactional(readOnly = true)
	public int effectiveBps(UUID appId, PaymentSettings general, String currency, String method) {
		return jdbc.sql("SELECT fee_bps FROM app_fee WHERE app_id = :app AND currency = :cur AND method = :m").param("app", appId).param("cur", currency)
			.param("m", method).query(Integer.class).optional().orElseGet(() -> general.feeBps(currency, method));
	}

	/** The general fees with the app's own ones on top. */
	public static Map<String, Map<String, Integer>> effective(Map<String, Map<String, Integer>> general, Map<String, Map<String, Integer>> overrides) {
		Map<String, Map<String, Integer>> out = new TreeMap<>();
		general.forEach((c, m) -> out.put(c, new TreeMap<>(m)));
		overrides.forEach((c, m) -> out.computeIfAbsent(c, k -> new TreeMap<>()).putAll(m));
		return out;
	}

	/** Effective fees of these apps, one map per app (apps without their own fee get the general fees). */
	@Transactional(readOnly = true)
	public Map<UUID, Map<String, Map<String, Integer>>> effective(Collection<UUID> apps, PaymentSettings general) {
		Map<UUID, Map<String, Map<String, Integer>>> own = overrides(apps);
		Map<UUID, Map<String, Map<String, Integer>>> out = new LinkedHashMap<>();
		for (UUID app : apps) {
			out.put(app, effective(general.feeBps(), own.getOrDefault(app, Map.of())));
		}
		return out;
	}

	/** {general, overrides, effective} for one app. */
	@Transactional(readOnly = true)
	public Map<String, Object> view(UUID appId) {
		PaymentSettings s = settings.get();
		Map<String, Map<String, Integer>> own = overrides(appId);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("general", s.feeBps());
		out.put("overrides", own);
		out.put("effective", effective(s.feeBps(), own));
		return out;
	}

	/** Every app's own fee, one row per (app, currency, method). */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> all() {
		return new ArrayList<>(jdbc.sql("SELECT * FROM app_fee ORDER BY app_id, currency, method").query((rs, n) -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("appId", rs.getObject("app_id", UUID.class));
			row.put("currency", rs.getString("currency"));
			row.put("method", rs.getString("method"));
			row.put("feeBps", rs.getInt("fee_bps"));
			row.put("updatedAt", rs.getTimestamp("updated_at").toInstant());
			row.put("updatedBy", rs.getObject("updated_by", UUID.class));
			return row;
		}).list());
	}

	/** MERGE {feeBps: {USD: {card: 450}}} into the app's own fees. ADMIN and above; audited (payment_fee.app_set). */
	@Transactional
	public void set(UUID appId, Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, java.util.Set.of("feeBps"), errors);
		Map<String, Map<String, Integer>> fees = Map.of();
		if (!body.containsKey("feeBps")) {
			errors.put("feeBps", "required, like {\"USD\": {\"card\": 450}} (450 = 4.5%)");
		}
		else {
			fees = SettingsService.readFeeBps(body.get("feeBps"), errors);
			if (errors.isEmpty() && fees.values().stream().allMatch(Map::isEmpty)) {
				errors.put("feeBps", "give at least one fee, like {\"USD\": {\"card\": 450}}");
			}
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		Map<String, Map<String, Integer>> before = overrides(appId);
		Timestamp now = Timestamp.from(clock.instant());
		fees.forEach((currency, byMethod) -> byMethod.forEach((method, bps) -> jdbc.sql("""
				INSERT INTO app_fee (app_id, currency, method, fee_bps, updated_at, updated_by) VALUES (:app, :cur, :m, :bps, :now, :by)
				ON CONFLICT (app_id, currency, method) DO UPDATE SET fee_bps = EXCLUDED.fee_bps, updated_at = EXCLUDED.updated_at, updated_by = EXCLUDED.updated_by""")
			.param("app", appId).param("cur", currency).param("m", method).param("bps", bps).param("now", now).param("by", actor.id()).update()));
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("appId", appId.toString());
		meta.put("feeBps", fees);
		meta.put("before", before);
		meta.put("general", settings.get().feeBps());
		audit.record(actor.id().toString(), actor.role().name(), "payment_fee.app_set", "mini_app", appId.toString(), meta, actor.ip());
	}

	/** Back to the general fee for one currency and method. ADMIN and above; audited (payment_fee.app_clear) when there was one. */
	@Transactional
	public void clear(UUID appId, String currencyParam, String methodParam, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Map<String, String> errors = new LinkedHashMap<>();
		String currency = Fields.currency(currencyParam);
		if (currency == null) {
			errors.put("currency", "USD or ETB");
		}
		String method = methodParam == null ? null : methodParam.trim().toLowerCase(java.util.Locale.ROOT);
		if (!SettingsService.METHODS.contains(method)) {
			errors.put("method", "card");
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		Integer old = jdbc.sql("DELETE FROM app_fee WHERE app_id = :app AND currency = :cur AND method = :m RETURNING fee_bps").param("app", appId)
			.param("cur", currency).param("m", method).query(Integer.class).optional().orElse(null);
		if (old == null) {
			return;
		}
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("appId", appId.toString());
		meta.put("currency", currency);
		meta.put("method", method);
		meta.put("before", old);
		meta.put("general", settings.get().feeBps(currency, method));
		audit.record(actor.id().toString(), actor.role().name(), "payment_fee.app_clear", "mini_app", appId.toString(), meta, actor.ip());
	}

}
