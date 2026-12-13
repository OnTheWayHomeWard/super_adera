package app.adera.user.activity;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import app.adera.user.admin.ApiException;
import app.adera.user.profile.ProfileService;
import app.adera.user.profile.ValidationFailedException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the super app tells Adera about activity cards (docs section 17): a user's report of one card, and the counts of cards the
 * phone dropped because they broke a rule (or the feed failed). Both only for apps the user has a pseudonymous id for (opened at least
 * once): a phone can only have shown cards from those.
 */
@Service
public class ActivityFeedbackService {

	public static final Set<String> REPORT_REASONS = Set.of("SPAM", "MISLEADING", "OFFENSIVE", "SCAM", "OTHER");
	public static final Set<String> DROP_REASONS = Set.of("type_not_allowed", "expiry_too_long", "too_large", "over_max_cards", "invalid_card",
			"feed_error", "feed_timeout");
	static final Pattern CARD_ID = Pattern.compile("^[A-Za-z0-9_.:-]{1,64}$");
	static final int MAX_NOTE = 500;
	static final int MAX_CARD_BYTES = 8192;
	static final int REPORTS_PER_DAY = 20;
	static final int MAX_DROP_ITEMS = 50;
	static final int MAX_DROP_COUNT = 1000;

	private final JdbcClient jdbc;
	private final ProfileService profiles;
	private final JsonMapper mapper;
	private final Clock clock;

	public ActivityFeedbackService(JdbcClient jdbc, ProfileService profiles, JsonMapper mapper, Clock clock) {
		this.jdbc = jdbc;
		this.profiles = profiles;
		this.mapper = mapper;
		this.clock = clock;
	}

	/** {appId, cardId, reason, note?, card} -> the new report's id. At most 20 reports per user in 24 hours (429 rate_limited). */
	@Transactional
	public UUID report(UUID userId, Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		for (String k : body.keySet()) {
			if (!Set.of("appId", "cardId", "reason", "note", "card").contains(k)) {
				errors.put(k, "unknown field");
			}
		}
		UUID appId = uuid(body.get("appId"), "appId", errors);
		Object cardId = body.get("cardId");
		if (!(cardId instanceof String c) || !CARD_ID.matcher(c).matches()) {
			errors.put("cardId", "required: the card's id (1 to 64 characters: letters, digits, _ . : -)");
		}
		Object reason = body.get("reason");
		if (!(reason instanceof String r) || !REPORT_REASONS.contains(r)) {
			errors.put("reason", "must be SPAM, MISLEADING, OFFENSIVE, SCAM or OTHER");
		}
		String note = null;
		if (body.get("note") != null) {
			if (!(body.get("note") instanceof String n) || n.strip().length() > MAX_NOTE) {
				errors.put("note", "text of at most " + MAX_NOTE + " characters");
			}
			else if (!n.isBlank()) {
				note = n.strip();
			}
		}
		String card = null;
		if (!(body.get("card") instanceof Map<?, ?> cardObject)) {
			errors.put("card", "required: the card as the app showed it (a JSON object)");
		}
		else {
			card = mapper.writeValueAsString(cardObject);
			if (card.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_CARD_BYTES) {
				errors.put("card", "too large (max " + MAX_CARD_BYTES + " bytes)");
			}
		}
		if (!errors.isEmpty()) {
			throw new ValidationFailedException(errors);
		}
		ActivitySourceService.activeUser(profiles, userId);
		if (!hasAlias(userId, appId)) {
			throw new ValidationFailedException("appId", "not an app you have opened");
		}
		Instant now = clock.instant();
		// lock the user's profile row so two reports sent at the same moment cannot both pass the limit
		jdbc.sql("SELECT id FROM app_user WHERE id = :u FOR UPDATE").param("u", userId).query(UUID.class).optional();
		long recent = jdbc.sql("SELECT count(*) FROM activity_report WHERE user_id = :u AND created_at > :since")
			.param("u", userId).param("since", Timestamp.from(now.minus(Duration.ofDays(1)))).query(Long.class).single();
		if (recent >= REPORTS_PER_DAY) {
			throw new ApiException(429, "rate_limited");
		}
		UUID id = UUID.randomUUID();
		jdbc.sql("""
				INSERT INTO activity_report (id, app_id, user_id, card_id, reason, note, card, status, created_at)
				VALUES (:id, :app, :u, :card_id, :reason, :note, CAST(:card AS jsonb), 'OPEN', :now)""")
			.param("id", id).param("app", appId).param("u", userId).param("card_id", cardId).param("reason", reason).param("note", note)
			.param("card", card).param("now", Timestamp.from(now)).update();
		return id;
	}

	/**
	 * {"items": [{appId, reason, count}]} (at most 50 items, count 1..1000 each): adds to today's (UTC) counts. Items for an app the user
	 * has no id for are skipped without an error (a phone may still hold cards of an app it no longer has).
	 */
	@Transactional
	public void drops(UUID userId, Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		for (String k : body.keySet()) {
			if (!k.equals("items")) {
				errors.put(k, "unknown field");
			}
		}
		if (!(body.get("items") instanceof List<?> items) || items.size() > MAX_DROP_ITEMS) {
			errors.put("items", "required: a list of at most " + MAX_DROP_ITEMS + " items {appId, reason, count}");
			throw new ValidationFailedException(errors);
		}
		Map<String, Long> counts = new LinkedHashMap<>();   // "appId|reason" -> count, duplicates added up
		for (int i = 0; i < items.size(); i++) {
			String p = "items[" + i + "].";
			if (!(items.get(i) instanceof Map<?, ?> item)) {
				errors.put("items[" + i + "]", "must be an object {appId, reason, count}");
				continue;
			}
			for (Object k : item.keySet()) {
				if (!Set.of("appId", "reason", "count").contains(String.valueOf(k))) {
					errors.put(p + k, "unknown field");
				}
			}
			UUID appId = uuid(item.get("appId"), p + "appId", errors);
			Object reason = item.get("reason");
			if (!(reason instanceof String r) || !DROP_REASONS.contains(r)) {
				errors.put(p + "reason", "must be one of " + String.join(", ", DROP_REASONS.stream().sorted().toList()));
			}
			Object count = item.get("count");
			if (!(count instanceof Integer c) || c < 1 || c > MAX_DROP_COUNT) {
				errors.put(p + "count", "a whole number from 1 to " + MAX_DROP_COUNT);
			}
			if (appId != null && reason instanceof String r && count instanceof Integer c) {
				counts.merge(appId + "|" + r, (long) c, Long::sum);
			}
		}
		if (!errors.isEmpty()) {
			throw new ValidationFailedException(errors);
		}
		ActivitySourceService.activeUser(profiles, userId);
		Set<UUID> mine = Set.copyOf(jdbc.sql("SELECT app_id FROM app_user_alias WHERE user_id = :u").param("u", userId).query(UUID.class).list());
		LocalDate day = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
		counts.forEach((key, count) -> {
			String[] parts = key.split("\\|", 2);
			UUID appId = UUID.fromString(parts[0]);
			if (!mine.contains(appId)) {
				return;
			}
			jdbc.sql("""
					INSERT INTO activity_drop_daily (app_id, day, reason, count) VALUES (:app, :day, :reason, :count)
					ON CONFLICT (app_id, day, reason) DO UPDATE SET count = activity_drop_daily.count + EXCLUDED.count""")
				.param("app", appId).param("day", day).param("reason", parts[1]).param("count", count).update();
		});
	}

	private boolean hasAlias(UUID userId, UUID appId) {
		return jdbc.sql("SELECT count(*) FROM app_user_alias WHERE user_id = :u AND app_id = :a").param("u", userId).param("a", appId)
			.query(Long.class).single() > 0;
	}

	private static UUID uuid(Object raw, String field, Map<String, String> errors) {
		try {
			return UUID.fromString(String.valueOf(raw));
		}
		catch (IllegalArgumentException e) {
			errors.put(field, "required: the app's id (uuid)");
			return null;
		}
	}

}
