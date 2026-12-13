package app.adera.user.partner;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.user.consent.ConsentService;
import app.adera.user.profile.NotFoundException;
import app.adera.user.profile.ValidationFailedException;
import app.adera.user.registry.RegistryAppClient;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * For partner-service only (internal secret; never routed by the gateway): what the partner portal may show about an app's users.
 * COUNTS and the app's own pseudonymous ids with each user's consent choices. Never a name, phone, email, Adera user id or anything
 * else that identifies a person; reporters of activity cards are never named either. Deleted users are left out.
 * Lists are newest first and page with {@code beforeAt} + {@code beforeId} (the last item's sort time and id or alias).
 */
@RestController
@RequestMapping("/internal/partner/apps/{appId}")
public class PartnerInternalController {

	private final JdbcClient jdbc;
	private final RegistryAppClient registry;
	private final Clock clock;

	public PartnerInternalController(JdbcClient jdbc, RegistryAppClient registry, Clock clock) {
		this.jdbc = jdbc;
		this.registry = registry;
		this.clock = clock;
	}

	/**
	 * total = users with an id for this app; active7d/active30d = opened it in that time; newLast30d = opened it for the first time in
	 * that time. byCapability: per capability staff granted the app, how many users granted / denied (blocked counts as denied) /
	 * were never asked. user.basic needs no dialog: everyone is connected except those who disconnected.
	 */
	@GetMapping("/users/stats")
	@Transactional(readOnly = true)
	public Map<String, Object> stats(@PathVariable UUID appId) {
		RegistryAppClient.AppInfo info = registry.app(appId.toString()).orElseThrow(() -> new NotFoundException("mini app"));
		Instant now = clock.instant();
		Map<String, Object> counts = jdbc.sql("""
				SELECT count(*) AS total,
				       count(*) FILTER (WHERE al.last_opened_at > :d7) AS active7d,
				       count(*) FILTER (WHERE al.last_opened_at > :d30) AS active30d,
				       count(*) FILTER (WHERE al.created_at > :d30) AS new30d
				FROM app_user_alias al JOIN app_user u ON u.id = al.user_id AND u.deleted_at IS NULL
				WHERE al.app_id = :a""")
			.param("a", appId).param("d7", Timestamp.from(now.minus(Duration.ofDays(7)))).param("d30", Timestamp.from(now.minus(Duration.ofDays(30))))
			.query().singleRow();
		long total = ((Number) counts.get("total")).longValue();
		Map<String, long[]> answers = new HashMap<>();
		jdbc.sql("""
				SELECT c.capability,
				       count(*) FILTER (WHERE c.state = 'GRANTED') AS granted,
				       count(*) FILTER (WHERE c.state IN ('DENIED', 'BLOCKED')) AS denied
				FROM app_consent c
				JOIN app_user u ON u.id = c.user_id AND u.deleted_at IS NULL
				JOIN app_user_alias al ON al.app_id = c.app_id AND al.user_id = c.user_id
				WHERE c.app_id = :a GROUP BY c.capability""")
			.param("a", appId)
			.query((rs, n) -> answers.put(rs.getString("capability"), new long[] { rs.getLong("granted"), rs.getLong("denied") })).list();
		List<Map<String, Object>> byCapability = new ArrayList<>();
		for (RegistryAppClient.GrantedPermission p : info.permissions()) {
			long[] c = answers.getOrDefault(p.capability(), new long[2]);
			long granted = c[0];
			long denied = c[1];
			if (ConsentService.USER_BASIC.equals(p.capability())) {
				granted = total - denied;
			}
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("key", p.capability());
			row.put("granted", granted);
			row.put("denied", denied);
			row.put("notAsked", Math.max(0, total - granted - denied));
			byCapability.add(row);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("total", total);
		out.put("active7d", ((Number) counts.get("active7d")).longValue());
		out.put("active30d", ((Number) counts.get("active30d")).longValue());
		out.put("newLast30d", ((Number) counts.get("new30d")).longValue());
		out.put("byCapability", byCapability);
		return out;
	}

	/** The app's users as the app knows them: its pseudonymous id, first and last opening, and the answer per granted capability
	 * (GRANTED, DENIED or NOT_ASKED; blocked reads as DENIED). Newest first ({@code beforeAt}/{@code beforeId}: firstOpenedAt and alias). */
	@GetMapping("/users")
	@Transactional(readOnly = true)
	public List<Map<String, Object>> users(@PathVariable UUID appId, @RequestParam(required = false) String beforeAt,
			@RequestParam(required = false) String beforeId, @RequestParam(defaultValue = "50") int limit) {
		RegistryAppClient.AppInfo info = registry.app(appId.toString()).orElseThrow(() -> new NotFoundException("mini app"));
		Instant before = instant(beforeAt);
		List<Map<String, Object>> rows = jdbc.sql("""
				SELECT al.alias, al.user_id, al.created_at, al.last_opened_at
				FROM app_user_alias al JOIN app_user u ON u.id = al.user_id AND u.deleted_at IS NULL
				WHERE al.app_id = :a AND (CAST(:at AS timestamptz) IS NULL OR (al.created_at, al.alias) < (CAST(:at AS timestamptz), CAST(:id AS varchar)))
				ORDER BY al.created_at DESC, al.alias DESC LIMIT :limit""")
			.param("a", appId).param("at", before == null ? null : Timestamp.from(before)).param("id", beforeId == null ? "" : beforeId)
			.param("limit", Math.max(1, Math.min(limit, 100)))
			.query((rs, n) -> {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("alias", rs.getString("alias"));
				row.put("userId", rs.getObject("user_id", UUID.class));
				row.put("firstOpenedAt", rs.getTimestamp("created_at").toInstant());
				row.put("lastOpenedAt", rs.getTimestamp("last_opened_at").toInstant());
				return row;
			}).list();
		Map<UUID, Map<String, String>> states = new HashMap<>();
		if (!rows.isEmpty()) {
			List<UUID> ids = rows.stream().map(r -> (UUID) r.get("userId")).toList();
			jdbc.sql("SELECT user_id, capability, state FROM app_consent WHERE app_id = :a AND user_id IN (:ids)").param("a", appId).param("ids", ids)
				.query((rs, n) -> states.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new HashMap<>())
					.put(rs.getString("capability"), rs.getString("state"))).list();
		}
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			UUID userId = (UUID) row.remove("userId");   // used for the join only; never leaves this service
			Map<String, String> mine = states.getOrDefault(userId, Map.of());
			Map<String, String> consents = new LinkedHashMap<>();
			for (RegistryAppClient.GrantedPermission p : info.permissions()) {
				String state = mine.get(p.capability());
				if (ConsentService.USER_BASIC.equals(p.capability())) {
					consents.put(p.capability(), "DENIED".equals(state) ? "DENIED" : "GRANTED");
				}
				else if ("GRANTED".equals(state)) {
					consents.put(p.capability(), "GRANTED");
				}
				else if ("DENIED".equals(state) || "BLOCKED".equals(state)) {
					consents.put(p.capability(), "DENIED");
				}
				else {
					consents.put(p.capability(), "NOT_ASKED");
				}
			}
			row.put("consents", consents);
			out.add(row);
		}
		return out;
	}

	/** Activity cards users reported in this app, without who reported them. */
	@GetMapping("/activity-reports")
	@Transactional(readOnly = true)
	public List<Map<String, Object>> activityReports(@PathVariable UUID appId, @RequestParam(required = false) String beforeAt,
			@RequestParam(required = false) UUID beforeId, @RequestParam(defaultValue = "50") int limit) {
		Instant before = instant(beforeAt);
		return jdbc.sql("""
				SELECT id, card_id, reason, note, status, created_at FROM activity_report
				WHERE app_id = :a AND (CAST(:at AS timestamptz) IS NULL OR (created_at, id) < (CAST(:at AS timestamptz), CAST(:id AS uuid)))
				ORDER BY created_at DESC, id DESC LIMIT :limit""")
			.param("a", appId).param("at", before == null ? null : Timestamp.from(before))
			.param("id", beforeId == null ? new UUID(-1L, -1L).toString() : beforeId.toString())
			.param("limit", Math.max(1, Math.min(limit, 100)))
			.query((rs, n) -> {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("id", rs.getObject("id", UUID.class));
				row.put("kind", "ACTIVITY_CARD");
				row.put("cardId", rs.getString("card_id"));
				row.put("reason", rs.getString("reason"));
				row.put("note", rs.getString("note"));
				row.put("status", rs.getString("status"));
				row.put("createdAt", rs.getTimestamp("created_at").toInstant());
				return row;
			}).list();
	}

	private static Instant instant(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return Instant.parse(raw.trim());
		}
		catch (DateTimeParseException e) {
			throw new ValidationFailedException("beforeAt", "must be an ISO-8601 instant");
		}
	}

}
