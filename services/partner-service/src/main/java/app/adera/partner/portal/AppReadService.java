package app.adera.partner.portal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import app.adera.partner.client.RegistryClient;
import app.adera.partner.client.UserServiceClient;
import app.adera.partner.common.Cursor;
import app.adera.partner.config.PartnerProperties;
import org.springframework.stereotype.Service;

/**
 * Read models for the portal, from the services that own the data: app configuration and capabilities (registry), user counts and the
 * app's pseudonymous ids with consent choices (user-service), reviews and reports (registry + user-service). None of them names a
 * person: no names, phones, emails or Adera user ids, and never who wrote a report.
 */
@Service
public class AppReadService {

	private final RegistryClient registry;
	private final UserServiceClient users;
	private final String environment;

	public AppReadService(RegistryClient registry, UserServiceClient users, PartnerProperties props) {
		this.registry = registry;
		this.users = users;
		this.environment = props.environment().trim().toUpperCase(Locale.ROOT);
	}

	public record Page(List<Map<String, Object>> items, String nextCursor) {
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> config(UUID appId, AppRole role) {
		Map<String, Object> detail = (Map<String, Object>) registry.config(appId).get("detail");
		Map<String, Object> app = (Map<String, Object>) detail.get("app");
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("appId", app.get("id"));
		out.put("slug", app.get("slug"));
		out.put("status", app.get("status"));
		out.put("role", role.name());
		Map<String, Object> listing = new LinkedHashMap<>();
		Map<String, Object> name = (Map<String, Object>) app.get("name");
		Map<String, Object> description = (Map<String, Object>) app.get("description");
		List<String> categories = (List<String>) app.get("categories");
		listing.put("name", name);
		listing.put("description", description);
		listing.put("category", categories == null || categories.isEmpty() ? null : categories.get(0));
		listing.put("categories", categories);
		Set<String> languages = new LinkedHashSet<>();
		if (name != null) {
			languages.addAll(name.keySet());
		}
		if (description != null) {
			languages.addAll(description.keySet());
		}
		listing.put("languages", new ArrayList<>(languages));
		listing.put("logoUrl", app.get("logoUrl"));
		listing.put("brandColor", app.get("brandColor"));
		listing.put("markets", app.get("markets"));
		listing.put("publisher", app.get("publisher"));
		listing.put("ratingAvg", app.get("ratingAvg"));
		listing.put("ratingCount", app.get("ratingCount"));
		out.put("listing", listing);
		out.put("entryUrl", app.get("entryUrl"));
		out.put("allowedOrigins", app.get("allowedOrigins"));
		out.put("environment", environment);
		List<Map<String, Object>> envs = new ArrayList<>();
		for (Map<String, Object> e : (List<Map<String, Object>>) detail.getOrDefault("environments", List.of())) {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("environment", e.get("environment"));
			row.put("allowedIps", e.get("allowedCidrs"));
			row.put("callbackUrl", e.get("callbackUrl"));
			envs.add(row);
			if (environment.equals(e.get("environment"))) {
				out.put("allowedIps", e.get("allowedCidrs"));
				out.put("callbackUrl", e.get("callbackUrl"));
			}
		}
		out.putIfAbsent("allowedIps", List.of());
		out.putIfAbsent("callbackUrl", null);
		out.put("environments", envs);
		List<Map<String, Object>> limits = new ArrayList<>();
		for (Map<String, Object> l : (List<Map<String, Object>>) detail.getOrDefault("notificationLimits", List.of())) {
			Map<String, Object> row = new LinkedHashMap<>(l);
			row.put("usedToday", null);   // today's usage lives in notification-service, which has no internal read for it yet
			limits.add(row);
		}
		out.put("notificationLimits", limits);
		Map<String, Object> activity = (Map<String, Object>) detail.get("activitySettings");
		if (activity != null) {
			activity = new LinkedHashMap<>(activity);
			activity.remove("killedBy");
			activity.remove("appId");
		}
		out.put("activitySettings", activity);
		out.put("paymentSettings", detail.get("payment"));
		List<Map<String, Object>> keys = new ArrayList<>();
		for (Map<String, Object> k : (List<Map<String, Object>>) detail.getOrDefault("keys", List.of())) {
			keys.add(new LinkedHashMap<>(k));
		}
		out.put("keys", keys);
		out.put("updatedAt", app.get("updatedAt"));
		return out;
	}

	/** Every capability Adera has, with this app's state: GRANTED (staff allowed it) or NOT_GRANTED. */
	@SuppressWarnings("unchecked")
	public List<Map<String, Object>> capabilities(UUID appId) {
		Map<String, Object> config = registry.config(appId);
		Map<String, Object> detail = (Map<String, Object>) config.get("detail");
		Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
		for (Map<String, Object> c : (List<Map<String, Object>>) detail.getOrDefault("capabilities", List.of())) {
			rows.put(String.valueOf(c.get("capability")), c);
		}
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, Object> c : (List<Map<String, Object>>) config.getOrDefault("catalog", List.of())) {
			Map<String, Object> row = rows.get(String.valueOf(c.get("key")));
			boolean granted = row != null && "GRANTED".equals(row.get("state"));
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("key", c.get("key"));
			item.put("label", c.get("label"));
			item.put("group", c.get("group"));
			item.put("description", c.get("description"));
			item.put("state", granted ? "GRANTED" : "NOT_GRANTED");
			item.put("purpose", granted ? row.get("purpose") : null);
			item.put("defaultPurpose", c.get("defaultPurpose"));
			item.put("sensitive", c.get("sensitive"));
			out.add(item);
		}
		return out;
	}

	public Map<String, Object> userStats(UUID appId) {
		return users.stats(appId);
	}

	public Page users(UUID appId, String cursor, int limit) {
		Cursor c = Cursor.parse(cursor);
		int size = clamp(limit);
		List<Map<String, Object>> rows = users.users(appId, c == null ? null : c.at().toString(), c == null ? null : c.id(), size + 1);
		String next = null;
		if (rows.size() > size) {
			rows = rows.subList(0, size);
			Map<String, Object> last = rows.get(size - 1);
			next = new Cursor(java.time.Instant.parse(String.valueOf(last.get("firstOpenedAt"))), String.valueOf(last.get("alias"))).encode();
		}
		return new Page(rows, next);
	}

	@SuppressWarnings("unchecked")
	public Map<String, Object> reviews(UUID appId, String cursor, int limit) {
		Cursor c = Cursor.parse(cursor);
		int size = clamp(limit);
		Map<String, Object> res = registry.reviews(appId, c == null ? null : c.at().toString(), c == null ? null : c.id(), size + 1);
		List<Map<String, Object>> items = new ArrayList<>((List<Map<String, Object>>) res.get("items"));
		String next = null;
		if (items.size() > size) {
			items = items.subList(0, size);
			next = cursorOf(items.get(size - 1));
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", items);
		out.put("nextCursor", next);
		out.put("average", res.get("average"));
		out.put("count", res.get("count"));
		return out;
	}

	/** Catalog reports (registry) and activity-card reports (user-service), merged newest first; never who reported. */
	public Page reports(UUID appId, String cursor, int limit) {
		Cursor c = Cursor.parse(cursor);
		int size = clamp(limit);
		String at = c == null ? null : c.at().toString();
		String id = c == null ? null : c.id();
		List<Map<String, Object>> merged = new ArrayList<>();
		merged.addAll(registry.reports(appId, at, id, size + 1));
		merged.addAll(users.activityReports(appId, at, id, size + 1));
		// same order as both sources: time, then id (canonical uuid text sorts like Postgres compares uuids)
		merged.sort(Comparator.<Map<String, Object>, java.time.Instant>comparing(r -> java.time.Instant.parse(String.valueOf(r.get("createdAt"))))
			.thenComparing(r -> String.valueOf(r.get("id"))).reversed());
		String next = null;
		if (merged.size() > size) {
			merged = new ArrayList<>(merged.subList(0, size));
			next = cursorOf(merged.get(size - 1));
		}
		return new Page(merged, next);
	}

	private static String cursorOf(Map<String, Object> row) {
		return new Cursor(java.time.Instant.parse(String.valueOf(row.get("createdAt"))), String.valueOf(row.get("id"))).encode();
	}

	private static int clamp(int limit) {
		return Math.max(1, Math.min(limit, 100));
	}

}
