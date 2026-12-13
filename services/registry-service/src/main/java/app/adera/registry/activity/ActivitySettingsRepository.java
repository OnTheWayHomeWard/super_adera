package app.adera.registry.activity;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** {@code app_activity_settings} (one row per configured app) and the single-row {@code activity_global}. */
@Repository
public class ActivitySettingsRepository {

	/** One app's activity settings, as the staff API shows them. {@code updatedAt} is null for the defaults of an app without a row. */
	public record Settings(UUID appId, boolean enabled, List<String> allowedTypes, int maxCards, int maxHours, int minRefreshSeconds,
			int maxCardBytes, String feedUrl, String answerUrl, boolean killed, String killReason, Instant killedAt, UUID killedBy,
			Instant updatedAt) {

		static final int DEFAULT_MAX_CARDS = 3;
		static final int DEFAULT_MAX_HOURS = 24;
		static final int DEFAULT_MIN_REFRESH_SECONDS = 120;
		static final int DEFAULT_MAX_CARD_BYTES = 4096;

		/** What an app without a row has: activities off, no types, the default limits. */
		public static Settings defaults(UUID appId) {
			return new Settings(appId, false, List.of(), DEFAULT_MAX_CARDS, DEFAULT_MAX_HOURS, DEFAULT_MIN_REFRESH_SECONDS, DEFAULT_MAX_CARD_BYTES,
					null, null, false, null, null, null, null);
		}

	}

	public record Global(boolean killAll, String reason, Instant updatedAt, UUID updatedBy) {
	}

	private static final String COLUMNS = """
			app_id, enabled, allowed_types::text AS types, max_cards, max_hours, min_refresh_seconds, max_card_bytes, feed_url, answer_url,
			killed, kill_reason, killed_at, killed_by, updated_at""";

	private final JdbcClient jdbc;
	private final JsonMapper mapper;

	public ActivitySettingsRepository(JdbcClient jdbc, JsonMapper mapper) {
		this.jdbc = jdbc;
		this.mapper = mapper;
	}

	public Optional<Settings> find(UUID appId) {
		return jdbc.sql("SELECT " + COLUMNS + " FROM app_activity_settings WHERE app_id = :id").param("id", appId).query(this::row).optional();
	}

	/** Every app that has a row (the internal list user-service caches). */
	public List<Settings> all() {
		return jdbc.sql("SELECT " + COLUMNS + " FROM app_activity_settings ORDER BY app_id").query(this::row).list();
	}

	/** Apps whose staff grant of {@code activity.post} is GRANTED (gate 1; the user's own consent is gate 2, in user-service). */
	public java.util.Set<UUID> activityPostGranted() {
		return new java.util.HashSet<>(jdbc.sql("SELECT app_id FROM app_capability WHERE capability = 'activity.post' AND state = 'GRANTED'")
			.query(UUID.class).list());
	}

	/** Writes the configurable part; the kill columns are left alone (they change only through kill / unkill). */
	public void upsertSettings(Settings s, UUID by, Instant now) {
		jdbc.sql("""
				INSERT INTO app_activity_settings (app_id, enabled, allowed_types, max_cards, max_hours, min_refresh_seconds, max_card_bytes,
				                                   feed_url, answer_url, updated_at, updated_by)
				VALUES (:id, :enabled, CAST(:types AS jsonb), :cards, :hours, :refresh, :bytes, :feed, :answer, :now, :by)
				ON CONFLICT (app_id) DO UPDATE
				SET enabled = :enabled, allowed_types = CAST(:types AS jsonb), max_cards = :cards, max_hours = :hours,
				    min_refresh_seconds = :refresh, max_card_bytes = :bytes, feed_url = :feed, answer_url = :answer,
				    updated_at = :now, updated_by = :by""")
			.param("id", s.appId()).param("enabled", s.enabled()).param("types", mapper.writeValueAsString(s.allowedTypes()))
			.param("cards", s.maxCards()).param("hours", s.maxHours()).param("refresh", s.minRefreshSeconds()).param("bytes", s.maxCardBytes())
			.param("feed", s.feedUrl()).param("answer", s.answerUrl()).param("now", Timestamp.from(now)).param("by", by).update();
	}

	/** Kill (with reason) or unkill (reason null). Creates a row with the defaults when the app has none, so an app can be killed before it is configured. */
	public void setKilled(UUID appId, boolean killed, String reason, UUID by, Instant now) {
		Timestamp at = killed ? Timestamp.from(now) : null;
		UUID killedBy = killed ? by : null;
		jdbc.sql("""
				INSERT INTO app_activity_settings (app_id, killed, kill_reason, killed_at, killed_by, updated_at, updated_by)
				VALUES (:id, :killed, :reason, :at, :killedBy, :now, :by)
				ON CONFLICT (app_id) DO UPDATE
				SET killed = :killed, kill_reason = :reason, killed_at = :at, killed_by = :killedBy, updated_at = :now, updated_by = :by""")
			.param("id", appId).param("killed", killed).param("reason", killed ? reason : null).param("at", at).param("killedBy", killedBy)
			.param("now", Timestamp.from(now)).param("by", by).update();
	}

	public Global global() {
		return jdbc.sql("SELECT kill_all, reason, updated_at, updated_by FROM activity_global WHERE id = 1")
			.query((rs, n) -> new Global(rs.getBoolean("kill_all"), rs.getString("reason"), instant(rs.getTimestamp("updated_at")),
					rs.getObject("updated_by", UUID.class)))
			.optional().orElse(new Global(false, null, null, null));
	}

	public void setGlobal(boolean killAll, String reason, UUID by, Instant now) {
		jdbc.sql("""
				INSERT INTO activity_global (id, kill_all, reason, updated_at, updated_by) VALUES (1, :kill, :reason, :now, :by)
				ON CONFLICT (id) DO UPDATE SET kill_all = :kill, reason = :reason, updated_at = :now, updated_by = :by""")
			.param("kill", killAll).param("reason", reason).param("now", Timestamp.from(now)).param("by", by).update();
	}

	@SuppressWarnings("unchecked")
	private Settings row(ResultSet rs, int n) throws SQLException {
		String types = rs.getString("types");
		return new Settings(rs.getObject("app_id", UUID.class), rs.getBoolean("enabled"), types == null ? List.of() : mapper.readValue(types, List.class),
				rs.getInt("max_cards"), rs.getInt("max_hours"), rs.getInt("min_refresh_seconds"), rs.getInt("max_card_bytes"), rs.getString("feed_url"),
				rs.getString("answer_url"), rs.getBoolean("killed"), rs.getString("kill_reason"), instant(rs.getTimestamp("killed_at")),
				rs.getObject("killed_by", UUID.class), instant(rs.getTimestamp("updated_at")));
	}

	private static Instant instant(Timestamp t) {
		return t == null ? null : t.toInstant();
	}

}
