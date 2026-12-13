package app.adera.user.activity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import app.adera.user.admin.ApiException;
import app.adera.user.config.UserProperties;
import app.adera.user.profile.AppUser;
import app.adera.user.profile.ProfileService;
import app.adera.user.registry.RegistryAppClient;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /api/v1/activity-sources} (docs section 17, "Adera: GET /api/v1/activity-sources"): which mini apps the super app may
 * fetch this user's activity cards from, each with a signed ticket. Writes nothing.
 *
 * <p>An app is a source when ALL hold: activities enabled and not killed (per app and globally), the app is LIVE, staff granted it
 * {@code activity.post}, it has a feed and an answer URL, the user has a pseudonymous id for it (opened it at least once), the user
 * allowed {@code activity.post} (GRANTED), and the user opened it within the last {@code sourceInactiveDays}. At most
 * {@code maxSources}, most recently opened first. Every other configured app the user has an id for is listed in {@code removed}, so
 * the phone deletes its cached cards at once.
 *
 * <p>The ETag covers the answer WITHOUT the tickets (and with the logo's id instead of its signed link, which changes on every read), so a
 * phone that is up to date gets 304 and nothing is signed.
 */
@Service
public class ActivitySourceService {

	/** Partner apps; Adera's own source (planned) will be 0, shown first. */
	static final int PARTNER_PRIORITY = 10;
	static final Set<String> LANGS = Set.of("en", "am", "om");

	/** The answer, or only the ETag when the phone's copy is current ({@code body} null: 304). */
	public record Result(String etag, Map<String, Object> body) {
	}

	private record AliasRow(UUID appId, String alias, Instant lastOpenedAt) {
	}

	private final JdbcClient jdbc;
	private final ActivitySettingsCache settings;
	private final ActivityTicketClient tickets;
	private final ProfileService profiles;
	private final JsonMapper mapper;
	private final Clock clock;
	private final UserProperties.Activity limits;

	public ActivitySourceService(JdbcClient jdbc, ActivitySettingsCache settings, ActivityTicketClient tickets, ProfileService profiles,
			JsonMapper mapper, Clock clock, UserProperties props) {
		this.jdbc = jdbc;
		this.settings = settings;
		this.tickets = tickets;
		this.profiles = profiles;
		this.mapper = mapper;
		this.clock = clock;
		this.limits = props.activity();
	}

	public Result sources(UUID userId, String ifNoneMatch) {
		AppUser user = activeUser(profiles, userId);
		String lang = LANGS.contains(user.getLanguage()) ? user.getLanguage() : "en";
		RegistryAppClient.ActivitySettings all = settings.get();
		Map<UUID, RegistryAppClient.ActivityApp> configured = new LinkedHashMap<>();
		for (RegistryAppClient.ActivityApp app : all.apps()) {
			configured.put(app.appId(), app);
		}

		List<AliasRow> aliases = jdbc.sql("SELECT app_id, alias, last_opened_at FROM app_user_alias WHERE user_id = :u ORDER BY last_opened_at DESC, app_id")
			.param("u", userId)
			.query((rs, n) -> new AliasRow(rs.getObject("app_id", UUID.class), rs.getString("alias"), rs.getTimestamp("last_opened_at").toInstant()))
			.list().stream().filter(a -> configured.containsKey(a.appId())).toList();
		Set<UUID> consented = new HashSet<>(jdbc.sql("SELECT app_id FROM app_consent WHERE user_id = :u AND capability = 'activity.post' AND state = 'GRANTED'")
			.param("u", userId).query(UUID.class).list());
		Instant cutoff = clock.instant().minus(Duration.ofDays(limits.sourceInactiveDays()));

		List<AliasRow> eligible = new ArrayList<>();
		List<String> removed = new ArrayList<>();
		for (AliasRow a : aliases) {
			RegistryAppClient.ActivityApp app = configured.get(a.appId());
			boolean ok = !all.killAll() && eligible.size() < limits.maxSources() && isSource(app) && consented.contains(a.appId())
					&& !a.lastOpenedAt().isBefore(cutoff);
			if (ok) {
				eligible.add(a);
			}
			else {
				removed.add(a.appId().toString());
			}
		}
		removed.sort(null);

		// the answer without tickets: what the ETag covers
		List<Map<String, Object>> sources = new ArrayList<>();
		List<Map<String, Object>> hashed = new ArrayList<>();
		for (AliasRow a : eligible) {
			RegistryAppClient.ActivityApp app = configured.get(a.appId());
			Map<String, Object> source = new LinkedHashMap<>();
			source.put("appId", app.appId().toString());
			source.put("name", app.name() == null ? Map.of() : new TreeMap<>(app.name()));
			source.put("logoUrl", app.logoUrl());
			source.put("priority", PARTNER_PRIORITY);
			source.put("feedUrl", app.feedUrl());
			source.put("answerUrl", app.answerUrl());
			source.put("limits", limitsOf(app));
			sources.add(source);
			Map<String, Object> h = new LinkedHashMap<>(source);
			h.put("logoUrl", app.logoImageId() == null ? null : app.logoImageId().toString());
			hashed.add(h);
		}
		Map<String, Object> canonical = new LinkedHashMap<>();
		canonical.put("killAll", all.killAll());
		canonical.put("lang", lang);
		canonical.put("sources", hashed);
		canonical.put("removed", removed);
		String etag = "\"src-" + sha256(mapper.writeValueAsBytes(canonical)).substring(0, 20) + "\"";
		if (matches(ifNoneMatch, etag)) {
			return new Result(etag, null);
		}

		// only now sign: one call for all of them
		List<ActivityTicketClient.Request> requests = new ArrayList<>();
		for (int i = 0; i < eligible.size(); i++) {
			RegistryAppClient.ActivityApp app = configured.get(eligible.get(i).appId());
			Map<String, Object> lim = new LinkedHashMap<>();
			lim.put("types", app.allowedTypes());
			lim.put("maxCards", app.maxCards());
			lim.put("maxHours", app.maxHours());
			lim.put("maxCardBytes", app.maxCardBytes());
			requests.add(new ActivityTicketClient.Request(app.appId(), eligible.get(i).alias(), lang, lim));
		}
		List<ActivityTicketClient.Ticket> signed = requests.isEmpty() ? List.of() : tickets.sign(requests);
		for (int i = 0; i < sources.size(); i++) {
			ActivityTicketClient.Ticket ticket = signed.get(i);
			Map<String, Object> withTicket = new LinkedHashMap<>();
			sources.get(i).forEach((k, v) -> {
				withTicket.put(k, v);
				if (k.equals("answerUrl")) {
					withTicket.put("ticket", ticket.token());
					withTicket.put("ticketExpiresAt", ticket.expiresAt() == null ? null : ticket.expiresAt().toString());
				}
			});
			sources.set(i, withTicket);
		}
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("killAll", all.killAll());
		body.put("sources", sources);
		body.put("removed", removed);
		return new Result(etag, body);
	}

	/** The user's profile, refused when the account is suspended or deleted (same codes as the consent endpoints). */
	static AppUser activeUser(ProfileService profiles, UUID userId) {
		AppUser user = profiles.getOrCreate(userId);
		if (user.getStatus() == AppUser.Status.SUSPENDED) {
			throw new ApiException(403, "account_suspended");
		}
		if (user.getStatus() != AppUser.Status.ACTIVE) {
			throw new ApiException(403, "account_deleted");
		}
		return user;
	}

	/** The app-side conditions (the user-side ones are checked by the caller). */
	static boolean isSource(RegistryAppClient.ActivityApp app) {
		return app.enabled() && !app.killed() && "LIVE".equals(app.status()) && app.activityPostGranted() && app.feedUrl() != null
				&& app.answerUrl() != null;
	}

	private static Map<String, Object> limitsOf(RegistryAppClient.ActivityApp app) {
		Map<String, Object> l = new LinkedHashMap<>();
		l.put("types", app.allowedTypes() == null ? List.of() : app.allowedTypes());
		l.put("maxCards", app.maxCards());
		l.put("maxHours", app.maxHours());
		l.put("maxCardBytes", app.maxCardBytes());
		l.put("minRefreshSeconds", app.minRefreshSeconds());
		return l;
	}

	/** If-None-Match may hold several tags, weak ones (W/"...") or *. */
	static boolean matches(String ifNoneMatch, String etag) {
		if (ifNoneMatch == null || ifNoneMatch.isBlank()) {
			return false;
		}
		for (String part : ifNoneMatch.split(",")) {
			String tag = part.strip();
			if (tag.startsWith("W/")) {
				tag = tag.substring(2);
			}
			if (tag.equals("*") || tag.equals(etag)) {
				return true;
			}
		}
		return false;
	}

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
