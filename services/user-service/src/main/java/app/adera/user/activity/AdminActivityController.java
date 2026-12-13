package app.adera.user.activity;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.adera.user.admin.ApiException;
import app.adera.user.admin.AuditClient;
import app.adera.user.admin.StaffRole;
import app.adera.user.profile.ValidationFailedException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Backoffice side of Activities (docs section 17): the queue of reported cards and the dropped-card counts of an app. Any staff role
 * reads; ADMIN resolves a report (audited in the central log). Reports never show who reported: staff judge the card, not the user.
 */
@RestController
public class AdminActivityController {

	static final Set<String> STATUSES = Set.of("OPEN", "DISMISSED", "ACTIONED");
	static final int PAGE = 50;

	private final JdbcClient jdbc;
	private final AuditClient audit;
	private final JsonMapper mapper;
	private final Clock clock;

	public AdminActivityController(JdbcClient jdbc, AuditClient audit, JsonMapper mapper, Clock clock) {
		this.jdbc = jdbc;
		this.audit = audit;
		this.mapper = mapper;
		this.clock = clock;
	}

	/** Newest first, {@value #PAGE} per page. {@code nextCursor} (null on the last page) is passed back as {@code cursor} for the next. */
	@GetMapping("/admin/api/v1/activity-reports")
	@Transactional(readOnly = true)
	public Map<String, Object> reports(@RequestParam(required = false) String status, @RequestParam(required = false) String appId,
			@RequestParam(required = false) String cursor) {
		StringBuilder where = new StringBuilder("WHERE true");
		Map<String, Object> params = new LinkedHashMap<>();
		if (status != null && !status.isBlank()) {
			String s = status.strip().toUpperCase(java.util.Locale.ROOT);
			if (!STATUSES.contains(s)) {
				throw new ValidationFailedException("status", "must be OPEN, DISMISSED or ACTIONED");
			}
			where.append(" AND status = :status");
			params.put("status", s);
		}
		if (appId != null && !appId.isBlank()) {
			try {
				params.put("app", UUID.fromString(appId.strip()));
			}
			catch (IllegalArgumentException e) {
				throw new ValidationFailedException("appId", "must be an app id (uuid)");
			}
			where.append(" AND app_id = :app");
		}
		if (cursor != null && !cursor.isBlank()) {
			Object[] c = decodeCursor(cursor);
			where.append(" AND (created_at, id) < (:cAt, :cId)");
			params.put("cAt", c[0]);
			params.put("cId", c[1]);
		}
		var query = jdbc.sql("""
				SELECT id, app_id, card_id, reason, note, card::text AS card, status, resolution_note, resolved_by, resolved_at, created_at
				FROM activity_report""" + " " + where + " ORDER BY created_at DESC, id DESC LIMIT " + (PAGE + 1));
		for (Map.Entry<String, Object> p : params.entrySet()) {
			query = query.param(p.getKey(), p.getValue());
		}
		List<Map<String, Object>> rows = new ArrayList<>(query.query((rs, n) -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("id", rs.getObject("id", UUID.class));
			row.put("appId", rs.getObject("app_id", UUID.class));
			row.put("cardId", rs.getString("card_id"));
			row.put("reason", rs.getString("reason"));
			row.put("note", rs.getString("note"));
			row.put("card", mapper.readValue(rs.getString("card"), Map.class));
			row.put("status", rs.getString("status"));
			row.put("resolutionNote", rs.getString("resolution_note"));
			row.put("resolvedBy", rs.getObject("resolved_by", UUID.class));
			row.put("resolvedAt", instant(rs.getTimestamp("resolved_at")));
			row.put("createdAt", instant(rs.getTimestamp("created_at")));
			return row;
		}).list());
		String next = null;
		if (rows.size() > PAGE) {
			rows = rows.subList(0, PAGE);
			Map<String, Object> last = rows.get(PAGE - 1);
			next = encodeCursor((Instant) last.get("createdAt"), (UUID) last.get("id"));
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", rows);
		out.put("nextCursor", next);
		return out;
	}

	/** {status: DISMISSED | ACTIONED, note?}. Only an OPEN report can be resolved (409 already_resolved). */
	@PostMapping("/admin/api/v1/activity-reports/{id}/resolve")
	@Transactional
	public Map<String, Object> resolve(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@RequestHeader(value = "X-Client-IP", required = false) String ip, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
		role.require(StaffRole.ADMIN);
		Map<String, String> errors = new LinkedHashMap<>();
		for (String k : body.keySet()) {
			if (!k.equals("status") && !k.equals("note")) {
				errors.put(k, "unknown field");
			}
		}
		Object status = body.get("status");
		if (!"DISMISSED".equals(status) && !"ACTIONED".equals(status)) {
			errors.put("status", "must be DISMISSED (nothing wrong) or ACTIONED (the app was dealt with)");
		}
		String note = body.get("note") == null ? null : String.valueOf(body.get("note")).strip();
		if (note != null && note.length() > ActivityFeedbackService.MAX_NOTE) {
			errors.put("note", "max " + ActivityFeedbackService.MAX_NOTE + " characters");
		}
		if (!errors.isEmpty()) {
			throw new ValidationFailedException(errors);
		}
		Map<String, Object> current = jdbc.sql("SELECT app_id, reason, status FROM activity_report WHERE id = :id FOR UPDATE").param("id", id)
			.query().listOfRows().stream().findFirst().orElseThrow(() -> new ApiException(404, "not_found"));
		if (!"OPEN".equals(current.get("status"))) {
			throw new ApiException(409, "already_resolved");
		}
		Instant now = clock.instant();
		jdbc.sql("UPDATE activity_report SET status = :s, resolution_note = :n, resolved_by = :by, resolved_at = :now WHERE id = :id")
			.param("s", status).param("n", note == null || note.isEmpty() ? null : note).param("by", staffId).param("now", Timestamp.from(now))
			.param("id", id).update();
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("appId", String.valueOf(current.get("app_id")));
		meta.put("reason", current.get("reason"));
		meta.put("status", status);
		meta.put("note", note);
		// in this transaction: if the audit entry cannot be written (503), the change is rolled back
		audit.record(staffId.toString(), role.name(), "activities.report_resolve", "activity_report", id.toString(), meta, ip);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", id);
		out.put("status", status);
		out.put("resolutionNote", note == null || note.isEmpty() ? null : note);
		out.put("resolvedBy", staffId);
		out.put("resolvedAt", now);
		return out;
	}

	/** The app's dropped-card counts for the last {@code days} days (today included, UTC), newest day first. */
	@GetMapping("/admin/api/v1/apps/{appId}/activity-drops")
	@Transactional(readOnly = true)
	public List<Map<String, Object>> drops(@PathVariable UUID appId, @RequestParam(defaultValue = "7") int days) {
		if (days < 1 || days > 90) {
			throw new ValidationFailedException("days", "must be a whole number from 1 to 90");
		}
		LocalDate from = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).minusDays(days - 1L);
		return jdbc.sql("SELECT day, reason, count FROM activity_drop_daily WHERE app_id = :a AND day >= :from ORDER BY day DESC, reason")
			.param("a", appId).param("from", from)
			.query((rs, n) -> {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("day", rs.getObject("day", LocalDate.class).toString());
				row.put("reason", rs.getString("reason"));
				row.put("count", rs.getLong("count"));
				return row;
			}).list();
	}

	static String encodeCursor(Instant createdAt, UUID id) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString((createdAt + "|" + id).getBytes(StandardCharsets.UTF_8));
	}

	static Object[] decodeCursor(String cursor) {
		try {
			String[] parts = new String(Base64.getUrlDecoder().decode(cursor.strip()), StandardCharsets.UTF_8).split("\\|", 2);
			return new Object[] { Timestamp.from(Instant.parse(parts[0])), UUID.fromString(parts[1]) };
		}
		catch (RuntimeException e) {
			throw new ValidationFailedException("cursor", "not a cursor from this list (use nextCursor as it was returned)");
		}
	}

	private static Instant instant(Timestamp t) {
		return t == null ? null : t.toInstant();
	}

}
