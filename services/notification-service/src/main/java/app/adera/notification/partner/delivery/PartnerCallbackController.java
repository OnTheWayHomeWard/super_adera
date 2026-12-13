package app.adera.notification.partner.delivery;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import app.adera.notification.partner.ApiException;
import app.adera.notification.partner.UpstreamUnavailableException;
import app.adera.notification.partner.auth.RegistryClient;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Another Adera service reports an event to an app ({@code POST /internal/partner-callbacks}, internal secret): today
 * payment-service with payment.succeeded and payment.failed. The event joins the same signed, 24-hour-retry callback queue
 * as status reports and consent events, addressed to the app's callback URL for this deployment's environment.
 * {@code id} is the caller's event id: sending the same id again (the caller retrying after a lost answer) queues nothing new,
 * and it is what the partner receives as Idempotency-Key.
 */
@RestController
public class PartnerCallbackController {

	private static final Set<String> EVENTS = Set.of("payment.succeeded", "payment.failed");
	private static final int MAX_DATA = 4096;

	private final RegistryClient registry;
	private final JdbcClient jdbc;
	private final JsonMapper mapper;

	public PartnerCallbackController(RegistryClient registry, JdbcClient jdbc, JsonMapper mapper) {
		this.registry = registry;
		this.jdbc = jdbc;
		this.mapper = mapper;
	}

	@PostMapping("/internal/partner-callbacks")
	public ResponseEntity<Map<String, Object>> accept(@RequestBody Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		UUID id = uuid(body.get("id"));
		if (id == null) {
			errors.put("id", "required: the event id (uuid), the same on every retry");
		}
		UUID appId = uuid(body.get("appId"));
		if (appId == null) {
			errors.put("appId", "required: the app's id (uuid)");
		}
		String event = body.get("event") instanceof String s && EVENTS.contains(s) ? s : null;
		if (event == null) {
			errors.put("event", "must be one of " + String.join(", ", new java.util.TreeSet<>(EVENTS)));
		}
		Map<?, ?> data = body.get("data") instanceof Map<?, ?> m ? m : null;
		if (data == null) {
			errors.put("data", "required: the event's fields (an object)");
		}
		else if (data.containsKey("event") || data.containsKey("environment")) {
			errors.put("data", "must not contain event or environment (added here)");
		}
		else if (mapper.writeValueAsString(data).length() > MAX_DATA) {
			errors.put("data", "at most " + MAX_DATA + " bytes");
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		Optional<RegistryClient.AppContext> ctx;
		try {
			ctx = registry.context(appId);
		}
		catch (UpstreamUnavailableException e) {
			throw new ApiException(503, "service_unavailable"); // the caller retries: the event is not lost
		}
		if (ctx.isEmpty()) {
			return skipped("unknown_app");
		}
		String url = ctx.get().callbackUrl();
		if (url == null || url.isBlank()) {
			return skipped("no_callback_url");
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("event", event);
		data.forEach((k, v) -> payload.put(String.valueOf(k), v));
		payload.put("environment", ctx.get().environment());
		Timestamp now = Timestamp.from(Instant.now());
		int inserted = jdbc.sql("""
				INSERT INTO callback (id, notification_id, url, payload, status, attempts, next_attempt_at, created_at, updated_at, event, app_id)
				VALUES (:id, NULL, :url, CAST(:payload AS jsonb), 'PENDING', 0, :now, :now, :now, :event, :app)
				ON CONFLICT (id) DO NOTHING""")
			.param("id", id).param("url", url).param("payload", mapper.writeValueAsString(payload)).param("now", now)
			.param("event", event).param("app", appId).update();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("queued", true);
		if (inserted == 0) {
			out.put("duplicate", true);
		}
		return ResponseEntity.accepted().body(out);
	}

	private static UUID uuid(Object value) {
		try {
			return value == null ? null : UUID.fromString(String.valueOf(value));
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static ResponseEntity<Map<String, Object>> skipped(String reason) {
		return ResponseEntity.ok(Map.of("queued", false, "reason", reason));
	}

}
