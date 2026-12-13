package app.adera.registry.activity;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.adera.registry.app.MiniAppRepository;
import app.adera.registry.audit.Actor;
import app.adera.registry.audit.AuditService;
import app.adera.registry.common.Errors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Staff side of Activities (docs section 17): per-app settings (approved card types, limits, the partner's feed and answer URLs),
 * the per-app kill switch and the global one. Every change is audited with the values that are now in force.
 */
@Service
public class ActivitySettingsService {

	/** Every card type the super app can draw (all in phase 1). */
	public static final List<String> TYPES = List.of("info", "yes_no", "choice", "dropdown", "multi_choice", "rating", "text", "status");

	static final Set<String> FIELDS = Set.of("enabled", "allowedTypes", "maxCards", "maxHours", "minRefreshSeconds", "maxCardBytes", "feedUrl",
			"answerUrl");
	static final int MAX_URL = 500;
	static final int MIN_REASON = 3;
	static final int MAX_REASON = 300;

	private final ActivitySettingsRepository settings;
	private final MiniAppRepository apps;
	private final AuditService audit;
	private final Clock clock;

	public ActivitySettingsService(ActivitySettingsRepository settings, MiniAppRepository apps, AuditService audit, Clock clock) {
		this.settings = settings;
		this.apps = apps;
		this.audit = audit;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public ActivitySettingsRepository.Settings get(UUID appId) {
		requireApp(appId);
		return settings.find(appId).orElse(ActivitySettingsRepository.Settings.defaults(appId));
	}

	/**
	 * MERGE, like payment settings: an omitted field keeps its current value (the defaults when the app has no settings yet); an explicit
	 * null puts the field back to its default: enabled -> false, allowedTypes -> [] (nothing approved), a limit -> its default, a URL -> none.
	 */
	@Transactional
	public ActivitySettingsRepository.Settings set(UUID appId, Map<String, Object> body, Actor actor) {
		requireApp(appId);
		Map<String, String> errors = new LinkedHashMap<>();
		for (String k : body.keySet()) {
			if (!FIELDS.contains(k)) {
				errors.put(k, "unknown field");
			}
		}
		ActivitySettingsRepository.Settings current = settings.find(appId).orElse(ActivitySettingsRepository.Settings.defaults(appId));
		boolean enabled = current.enabled();
		if (body.containsKey("enabled")) {
			Object raw = body.get("enabled");
			if (raw == null) {
				enabled = false;
			}
			else if (raw instanceof Boolean flag) {
				enabled = flag;
			}
			else {
				errors.put("enabled", "must be true or false (null = false)");
			}
		}
		List<String> types = current.allowedTypes();
		if (body.containsKey("allowedTypes")) {
			types = types(body.get("allowedTypes"), errors);
		}
		int maxCards = body.containsKey("maxCards") ? range(body, "maxCards", 1, 10, ActivitySettingsRepository.Settings.DEFAULT_MAX_CARDS, errors) : current.maxCards();
		int maxHours = body.containsKey("maxHours") ? range(body, "maxHours", 1, 720, ActivitySettingsRepository.Settings.DEFAULT_MAX_HOURS, errors) : current.maxHours();
		int minRefresh = body.containsKey("minRefreshSeconds")
				? range(body, "minRefreshSeconds", 30, 3600, ActivitySettingsRepository.Settings.DEFAULT_MIN_REFRESH_SECONDS, errors) : current.minRefreshSeconds();
		int maxBytes = body.containsKey("maxCardBytes")
				? range(body, "maxCardBytes", 512, 8192, ActivitySettingsRepository.Settings.DEFAULT_MAX_CARD_BYTES, errors) : current.maxCardBytes();
		String feedUrl = body.containsKey("feedUrl") ? url(body.get("feedUrl"), "feedUrl", errors) : current.feedUrl();
		String answerUrl = body.containsKey("answerUrl") ? url(body.get("answerUrl"), "answerUrl", errors) : current.answerUrl();
		if (!errors.isEmpty()) {
			throw new Errors.ValidationFailed(errors);
		}
		Instant now = clock.instant();
		ActivitySettingsRepository.Settings merged = new ActivitySettingsRepository.Settings(appId, enabled, types, maxCards, maxHours, minRefresh,
				maxBytes, feedUrl, answerUrl, current.killed(), current.killReason(), current.killedAt(), current.killedBy(), now);
		settings.upsertSettings(merged, actor == null ? null : actor.id(), now);
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("enabled", enabled);
		meta.put("allowedTypes", types);
		meta.put("maxCards", maxCards);
		meta.put("maxHours", maxHours);
		meta.put("minRefreshSeconds", minRefresh);
		meta.put("maxCardBytes", maxBytes);
		meta.put("feedUrl", feedUrl);
		meta.put("answerUrl", answerUrl);
		audit.record(actor, "activities.set", "mini_app", appId.toString(), meta);
		return settings.find(appId).orElseThrow();
	}

	/** The app's kill switch. Works also for an app that was never configured (a row with activities off is created). Killing again updates the reason. */
	@Transactional
	public ActivitySettingsRepository.Settings kill(UUID appId, Map<String, Object> body, Actor actor) {
		requireApp(appId);
		onlyReason(body);
		String reason = reason(body, true);
		boolean wasKilled = settings.find(appId).map(ActivitySettingsRepository.Settings::killed).orElse(false);
		settings.setKilled(appId, true, reason, actor == null ? null : actor.id(), clock.instant());
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("reason", reason);
		meta.put("wasKilled", wasKilled);
		audit.record(actor, "activities.kill", "mini_app", appId.toString(), meta);
		return settings.find(appId).orElseThrow();
	}

	/** Lifts the app's kill switch (its other settings are kept). The reason is optional and goes to the audit log only. Not killed: nothing changes. */
	@Transactional
	public ActivitySettingsRepository.Settings unkill(UUID appId, Map<String, Object> body, Actor actor) {
		requireApp(appId);
		onlyReason(body);
		String reason = reason(body, false);
		ActivitySettingsRepository.Settings current = settings.find(appId).orElse(null);
		if (current == null || !current.killed()) {
			return current == null ? ActivitySettingsRepository.Settings.defaults(appId) : current;
		}
		settings.setKilled(appId, false, null, actor == null ? null : actor.id(), clock.instant());
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("reason", reason);
		meta.put("killReason", current.killReason());
		meta.put("killedAt", current.killedAt() == null ? null : current.killedAt().toString());
		audit.record(actor, "activities.unkill", "mini_app", appId.toString(), meta);
		return settings.find(appId).orElseThrow();
	}

	@Transactional(readOnly = true)
	public ActivitySettingsRepository.Global global() {
		return settings.global();
	}

	/** {killAll, reason}: the reason is required when switching everything off (it is what the next staff member reads). */
	@Transactional
	public ActivitySettingsRepository.Global setGlobal(Map<String, Object> body, Actor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		for (String k : body.keySet()) {
			if (!k.equals("killAll") && !k.equals("reason")) {
				errors.put(k, "unknown field");
			}
		}
		if (!(body.get("killAll") instanceof Boolean killAll)) {
			errors.put("killAll", "required: true (stop activities of every app) or false");
			throw new Errors.ValidationFailed(errors);
		}
		String reason = null;
		try {
			reason = reason(body, killAll);
		}
		catch (Errors.ValidationFailed e) {
			errors.putAll(e.fields());
		}
		if (!errors.isEmpty()) {
			throw new Errors.ValidationFailed(errors);
		}
		ActivitySettingsRepository.Global before = settings.global();
		settings.setGlobal(killAll, reason, actor == null ? null : actor.id(), clock.instant());
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("killAll", killAll);
		meta.put("reason", reason);
		meta.put("previousKillAll", before.killAll());
		audit.record(actor, "activities.global_kill", "activity_global", "global", meta);
		return settings.global();
	}

	// ---------------------------------------------------------------- validation

	private void requireApp(UUID appId) {
		if (!apps.existsById(appId)) {
			throw new Errors.NotFound("mini app");
		}
	}

	static List<String> types(Object raw, Map<String, String> errors) {
		if (raw == null) {
			return List.of();
		}
		if (!(raw instanceof List<?> list)) {
			errors.put("allowedTypes", "must be a list like [\"yes_no\", \"choice\"] (or null for none)");
			return List.of();
		}
		List<String> out = new ArrayList<>();
		for (Object item : list) {
			String type = item instanceof String s ? s.strip().toLowerCase(Locale.ROOT) : null;
			if (type == null || !TYPES.contains(type)) {
				errors.put("allowedTypes", "unknown type '" + item + "' (use " + String.join(", ", TYPES) + ")");
				return List.of();
			}
			if (!out.contains(type)) {
				out.add(type);
			}
		}
		// stored in the catalog order, so the same choice always looks (and hashes) the same
		out.sort(java.util.Comparator.comparingInt(TYPES::indexOf));
		return out;
	}

	private static int range(Map<String, Object> body, String key, int min, int max, int fallback, Map<String, String> errors) {
		Object v = body.get(key);
		if (v == null) {
			return fallback;
		}
		if (v instanceof Integer i && i >= min && i <= max) {
			return i;
		}
		errors.put(key, "must be a whole number from " + min + " to " + max + " (null = " + fallback + ")");
		return fallback;
	}

	/**
	 * null clears the URL. Otherwise https://, or http:// to localhost / 127.0.0.1 only (a partner testing on their own machine, as for
	 * entryUrl), at most 500 characters, a host and no user name or password.
	 */
	static String url(Object raw, String field, Map<String, String> errors) {
		if (raw == null) {
			return null;
		}
		String s = raw instanceof String str ? str.strip() : "";
		URI uri = null;
		try {
			uri = URI.create(s);
		}
		catch (IllegalArgumentException e) {
			// reported below
		}
		String host = uri == null ? null : uri.getHost();
		boolean https = "https".equals(uri == null ? null : uri.getScheme());
		boolean localHttp = "http".equals(uri == null ? null : uri.getScheme()) && ("localhost".equals(host) || "127.0.0.1".equals(host));
		if (s.length() > MAX_URL) {
			errors.put(field, "max " + MAX_URL + " characters");
		}
		else if (uri == null || host == null || uri.getUserInfo() != null || !(https || localHttp)) {
			errors.put(field, "must be an https:// URL with a host and no user name or password (http:// only for localhost or 127.0.0.1)");
		}
		return s;
	}

	private static void onlyReason(Map<String, Object> body) {
		for (String k : body.keySet()) {
			if (!k.equals("reason")) {
				throw new Errors.ValidationFailed(k, "unknown field");
			}
		}
	}

	/** The reason of a kill (required) or unkill / global change (optional unless {@code required}): 3 to 300 characters. */
	private static String reason(Map<String, Object> body, boolean required) {
		Object raw = body.get("reason");
		String reason = raw == null ? null : String.valueOf(raw).strip();
		if (reason != null && reason.isEmpty()) {
			reason = null;
		}
		if ((reason == null && required) || (reason != null && (reason.length() < MIN_REASON || reason.length() > MAX_REASON))) {
			throw new Errors.ValidationFailed("reason", (required ? "required: " : "") + MIN_REASON + " to " + MAX_REASON
					+ " characters saying why (kept in the audit log)");
		}
		return reason;
	}

}
