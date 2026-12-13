package app.adera.registry.partner;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.registry.app.AppService;
import app.adera.registry.app.AppViews;
import app.adera.registry.app.Capability;
import app.adera.registry.app.MiniApp;
import app.adera.registry.app.MiniAppRepository;
import app.adera.registry.audit.Actor;
import app.adera.registry.auth.Role;
import app.adera.registry.common.Errors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * For partner-service only (internal secret; never routed by the gateway): what the partner portal shows about an app, and the change
 * requests it files. Nothing here names a user: reviews and reports come without the user id.
 * Lists are newest first and page with {@code beforeAt} + {@code beforeId} (the last item's createdAt and id).
 */
@RestController
@RequestMapping("/internal/partner")
public class PartnerInternalController {

	/** An app as the portal lists it. */
	public record AppSummary(UUID appId, String slug, Map<String, String> name, String status, String logoUrl) {
	}

	/** A capability of the catalog, as partners may see it. {@code sensitive}: it releases personal data or money (a purpose is required). */
	public record CatalogEntry(String key, String label, String group, String description, String defaultPurpose, boolean sensitive) {
	}

	private final MiniAppRepository apps;
	private final AppService appService;
	private final PartnerChangeService changes;
	private final JdbcClient jdbc;

	public PartnerInternalController(MiniAppRepository apps, AppService appService, PartnerChangeService changes, JdbcClient jdbc) {
		this.apps = apps;
		this.appService = appService;
		this.changes = changes;
		this.jdbc = jdbc;
	}

	/** Several apps at once ({@code ?ids=a,b}); unknown ids are skipped. */
	@GetMapping("/apps")
	@Transactional(readOnly = true)
	public List<AppSummary> apps(@RequestParam(defaultValue = "") String ids) {
		List<UUID> parsed = new ArrayList<>();
		for (String part : ids.split(",")) {
			if (!part.isBlank()) {
				try {
					parsed.add(UUID.fromString(part.trim()));
				}
				catch (IllegalArgumentException e) {
					throw new Errors.ValidationFailed("ids", "must be a comma-separated list of app ids");
				}
			}
		}
		return parsed.stream().distinct().limit(200).map(apps::findById).flatMap(Optional::stream)
			.map(a -> new AppSummary(a.getId(), a.getSlug(), a.getName(), a.getStatus().name(), appService.logoUrl(a))).toList();
	}

	/** The app's whole configuration (the staff detail view: listing, URLs, environments, limits, payment and activity settings,
	 * capability grants, public keys) plus the capability catalog. */
	@GetMapping("/apps/{appId}")
	@Transactional(readOnly = true)
	public Map<String, Object> app(@PathVariable UUID appId) {
		AppViews.AppDetail detail = appService.detail(appId);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("detail", detail);
		out.put("catalog", Arrays.stream(Capability.values())
			.map(c -> new CatalogEntry(c.key(), c.label(), c.group(), c.description(), c.defaultPurpose(), c.purposeRequired())).toList());
		return out;
	}

	/** Reviews of the app, hidden ones included (with their status), without the author. */
	@GetMapping("/apps/{appId}/reviews")
	@Transactional(readOnly = true)
	public Map<String, Object> reviews(@PathVariable UUID appId, @RequestParam(required = false) String beforeAt,
			@RequestParam(required = false) UUID beforeId, @RequestParam(defaultValue = "50") int limit) {
		MiniApp app = apps.findById(appId).orElseThrow(() -> new Errors.NotFound("mini app"));
		Instant before = instant(beforeAt);
		List<Map<String, Object>> items = jdbc.sql("""
				SELECT id, rating, comment, status, created_at FROM app_review
				WHERE app_id = :app AND (CAST(:at AS timestamptz) IS NULL OR (created_at, id) < (CAST(:at AS timestamptz), CAST(:id AS uuid)))
				ORDER BY created_at DESC, id DESC LIMIT :limit""")
			.param("app", appId).param("at", before == null ? null : Timestamp.from(before))
			.param("id", beforeId == null ? new UUID(-1L, -1L).toString() : beforeId.toString())
			.param("limit", Math.max(1, Math.min(limit, 100)))
			.query((rs, n) -> {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("id", rs.getObject("id", UUID.class));
				row.put("rating", rs.getInt("rating"));
				row.put("text", rs.getString("comment"));
				row.put("status", rs.getString("status"));
				row.put("createdAt", rs.getTimestamp("created_at").toInstant());
				return row;
			}).list();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", items);
		out.put("average", app.getRatingAvg());
		out.put("count", app.getRatingCount());
		return out;
	}

	/** Catalog reports about the app (user reports from the app's store page), without the reporter. */
	@GetMapping("/apps/{appId}/reports")
	@Transactional(readOnly = true)
	public List<Map<String, Object>> reports(@PathVariable UUID appId, @RequestParam(required = false) String beforeAt,
			@RequestParam(required = false) UUID beforeId, @RequestParam(defaultValue = "50") int limit) {
		if (!apps.existsById(appId)) {
			throw new Errors.NotFound("mini app");
		}
		Instant before = instant(beforeAt);
		return jdbc.sql("""
				SELECT id, reason, details, status, created_at FROM app_report
				WHERE app_id = :app AND (CAST(:at AS timestamptz) IS NULL OR (created_at, id) < (CAST(:at AS timestamptz), CAST(:id AS uuid)))
				ORDER BY created_at DESC, id DESC LIMIT :limit""")
			.param("app", appId).param("at", before == null ? null : Timestamp.from(before))
			.param("id", beforeId == null ? new UUID(-1L, -1L).toString() : beforeId.toString())
			.param("limit", Math.max(1, Math.min(limit, 100)))
			.query((rs, n) -> {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("id", rs.getObject("id", UUID.class));
				row.put("kind", "APP");
				row.put("reason", rs.getString("reason"));
				row.put("note", rs.getString("details"));
				row.put("status", rs.getString("status"));
				row.put("createdAt", rs.getTimestamp("created_at").toInstant());
				return row;
			}).list();
	}

	/**
	 * A change request: {@code {type, payload, dryRun, actor: {id, role, ip}}}. dryRun=true checks it with the staff rules and keeps
	 * nothing (when the partner files it); dryRun=false applies it as the approving staff member (actor required, ADMIN or above).
	 * Errors are the staff endpoints' own (400 validation_failed with fields, 409 with a code, 404).
	 */
	@PostMapping("/apps/{appId}/changes")
	public Map<String, Object> change(@PathVariable UUID appId, @RequestBody Map<String, Object> body) {
		Object type = body.get("type");
		Object payload = body.get("payload");
		if (payload != null && !(payload instanceof Map<?, ?>)) {
			throw new Errors.ValidationFailed("payload", "must be an object");
		}
		@SuppressWarnings("unchecked")
		Map<String, Object> p = payload == null ? Map.of() : (Map<String, Object>) payload;
		boolean dryRun = !Boolean.FALSE.equals(body.get("dryRun"));
		if (dryRun) {
			changes.check(appId, type == null ? null : String.valueOf(type), p);
			return Map.of("valid", true);
		}
		Actor actor = actor(body.get("actor"));
		changes.apply(appId, type == null ? null : String.valueOf(type), p, actor);
		return Map.of("applied", true);
	}

	private static Actor actor(Object raw) {
		if (!(raw instanceof Map<?, ?> m)) {
			throw new Errors.ValidationFailed("actor", "required to apply: {id, role, ip} of the approving staff member");
		}
		UUID id;
		try {
			id = UUID.fromString(String.valueOf(m.get("id")));
		}
		catch (IllegalArgumentException e) {
			throw new Errors.ValidationFailed("actor", "id must be the staff member's id (uuid)");
		}
		Role role = Role.parseOrNull(m.get("role") == null ? null : String.valueOf(m.get("role")));
		if (role == null || !role.atLeast(Role.ADMIN)) {
			throw new Errors.Forbidden("insufficient_role");
		}
		return new Actor(id, role, m.get("ip") == null ? null : String.valueOf(m.get("ip")));
	}

	private static Instant instant(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return Instant.parse(raw.trim());
		}
		catch (DateTimeParseException e) {
			throw new Errors.ValidationFailed("beforeAt", "must be an ISO-8601 instant");
		}
	}

}
