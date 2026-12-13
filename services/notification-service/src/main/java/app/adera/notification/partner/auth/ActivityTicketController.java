package app.adera.notification.partner.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import app.adera.notification.partner.ApiException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Signs activity tickets (docs section 17, "The activity ticket"): the short-lived JWT the super app sends to a mini app's feed and
 * answer endpoints. Same key, kid, algorithm and issuer as the launch tokens ({@link AderaJwt}), so a partner checks both with the one
 * public key at /.well-known/jwks.json, offline. user-service decides which apps a user may see cards from and asks for all their
 * tickets in ONE call; this endpoint only checks the shape and signs. Internal only (X-Internal-Secret), never routed by the gateway.
 *
 * <p>Claims, and nothing else: {@code iss} "adera", {@code aud} the app id, {@code sub} the user's pseudonymous id for that app,
 * {@code scope} "activity" (so a ticket is never mistaken for a launch token), {@code lang}, {@code lim} {types, maxCards, maxHours,
 * maxCardBytes}, {@code iat}, {@code exp} ten minutes later, {@code jti}.
 */
@RestController
public class ActivityTicketController {

	static final int LIFETIME_SECONDS = 600;
	static final int MAX_TICKETS = 50;
	static final Set<String> TYPES = Set.of("info", "yes_no", "choice", "dropdown", "multi_choice", "rating", "text", "status");
	static final Set<String> LANGS = Set.of("en", "am", "om");
	private static final Pattern ALIAS = Pattern.compile("^u_p_[A-Za-z0-9_]{1,60}$");

	private final AderaJwt jwt;

	public ActivityTicketController(AderaJwt jwt) {
		this.jwt = jwt;
	}

	/** {@code {"tickets": [{appId, alias, lang, lim}]}} (at most 50) -> {@code {"tickets": [{appId, token, expiresAt}]}} in the same order. */
	@PostMapping("/internal/activity-tickets")
	public Map<String, Object> sign(@RequestBody Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		for (String k : body.keySet()) {
			if (!k.equals("tickets")) {
				errors.put(k, "unknown field");
			}
		}
		if (!(body.get("tickets") instanceof List<?> list) || list.size() > MAX_TICKETS) {
			errors.put("tickets", "required: a list of at most " + MAX_TICKETS + " tickets");
			throw ApiException.validation(errors);
		}
		List<Map<String, Object>> claimsList = new ArrayList<>();
		Instant now = Instant.now();
		for (int i = 0; i < list.size(); i++) {
			Map<String, Object> claims = claims(list.get(i), "tickets[" + i + "].", now, errors);
			if (claims != null) {
				claimsList.add(claims);
			}
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		String expiresAt = now.plusSeconds(LIFETIME_SECONDS).toString();
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, Object> claims : claimsList) {
			Map<String, Object> ticket = new LinkedHashMap<>();
			ticket.put("appId", claims.get("aud"));
			ticket.put("token", jwt.sign(claims));
			ticket.put("expiresAt", expiresAt);
			out.add(ticket);
		}
		return Map.of("tickets", out);
	}

	/** The claims of one ticket, or null (with the problems added to {@code errors}). */
	private static Map<String, Object> claims(Object raw, String prefix, Instant now, Map<String, String> errors) {
		if (!(raw instanceof Map<?, ?> t)) {
			errors.put(prefix.substring(0, prefix.length() - 1), "must be an object {appId, alias, lang, lim}");
			return null;
		}
		int before = errors.size();
		for (Object k : t.keySet()) {
			if (!Set.of("appId", "alias", "lang", "lim").contains(String.valueOf(k))) {
				errors.put(prefix + k, "unknown field");
			}
		}
		UUID appId = null;
		try {
			appId = UUID.fromString(String.valueOf(t.get("appId")));
		}
		catch (IllegalArgumentException e) {
			errors.put(prefix + "appId", "required: the app's id (uuid)");
		}
		if (!(t.get("alias") instanceof String alias) || !ALIAS.matcher(alias).matches()) {
			errors.put(prefix + "alias", "required: the user's id for the app (starts with u_p_)");
		}
		if (!(t.get("lang") instanceof String lang) || !LANGS.contains(lang)) {
			errors.put(prefix + "lang", "required: en, am or om");
		}
		Map<String, Object> lim = lim(t.get("lim"), prefix + "lim", errors);
		if (errors.size() > before) {
			return null;
		}
		Map<String, Object> claims = new LinkedHashMap<>();
		claims.put("iss", AderaJwt.ISSUER);
		claims.put("aud", appId.toString());
		claims.put("sub", t.get("alias"));
		claims.put("scope", "activity");
		claims.put("lang", t.get("lang"));
		claims.put("lim", lim);
		claims.put("iat", now.getEpochSecond());
		claims.put("exp", now.plusSeconds(LIFETIME_SECONDS).getEpochSecond());
		claims.put("jti", UUID.randomUUID().toString());
		return claims;
	}

	/** {types, maxCards, maxHours, maxCardBytes} within the same bounds staff can set in registry-service. */
	private static Map<String, Object> lim(Object raw, String field, Map<String, String> errors) {
		if (!(raw instanceof Map<?, ?> m)) {
			errors.put(field, "required: {types, maxCards, maxHours, maxCardBytes}");
			return null;
		}
		for (Object k : m.keySet()) {
			if (!Set.of("types", "maxCards", "maxHours", "maxCardBytes").contains(String.valueOf(k))) {
				errors.put(field + "." + k, "unknown field");
			}
		}
		List<String> types = new ArrayList<>();
		if (m.get("types") instanceof List<?> list && list.size() <= TYPES.size()) {
			for (Object o : list) {
				if (o instanceof String s && TYPES.contains(s)) {
					types.add(s);
				}
				else {
					errors.put(field + ".types", "must be card types such as yes_no");
					break;
				}
			}
		}
		else {
			errors.put(field + ".types", "required: a list of card types");
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("types", types);
		out.put("maxCards", bounded(m.get("maxCards"), 1, 10, field + ".maxCards", errors));
		out.put("maxHours", bounded(m.get("maxHours"), 1, 720, field + ".maxHours", errors));
		out.put("maxCardBytes", bounded(m.get("maxCardBytes"), 512, 8192, field + ".maxCardBytes", errors));
		return out;
	}

	private static Integer bounded(Object raw, int min, int max, String field, Map<String, String> errors) {
		if (raw instanceof Integer i && i >= min && i <= max) {
			return i;
		}
		errors.put(field, "required: a whole number from " + min + " to " + max);
		return null;
	}

}
