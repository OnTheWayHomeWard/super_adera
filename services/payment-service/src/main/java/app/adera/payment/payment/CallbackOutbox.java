package app.adera.payment.payment;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.clients.NotificationClient;
import app.adera.payment.common.Times;
import app.adera.payment.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * payment.succeeded / payment.failed for the mini app. Written in the same transaction as the status change (an outbox), then
 * handed to notification-service, which signs it with Adera's key and delivers it to the app's callback URL with its 24-hour
 * retry schedule. Handing over is retried here (30 s, 1 m, 2 m ... at most 1 h apart, for 24 hours) while notification-service is
 * away; the outbox id travels along, so a repeated hand-over is recognised there and delivered once
 * (it is the partner's Idempotency-Key).
 */
@Component
public class CallbackOutbox {

	private static final Logger log = LoggerFactory.getLogger(CallbackOutbox.class);
	static final Duration WINDOW = Duration.ofHours(24);

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final NotificationClient notification;
	private final PaymentProperties props;
	private final Clock clock;

	public CallbackOutbox(JdbcClient jdbc, JsonMapper json, NotificationClient notification, PaymentProperties props, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.notification = notification;
		this.props = props;
		this.clock = clock;
	}

	/** Must be called inside the transaction that changed the payment. One event of each kind per payment. */
	void enqueue(PaymentService.Payment p, String event) {
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.sql("""
				INSERT INTO callback_outbox (id, payment_id, app_id, event, data, status, next_attempt_at, created_at, updated_at)
				VALUES (:id, :p, :app, :event, CAST(:data AS jsonb), 'PENDING', :now, :now, :now) ON CONFLICT (payment_id, event) DO NOTHING""")
			.param("id", UUID.randomUUID()).param("p", p.id()).param("app", p.appId()).param("event", event)
			.param("data", json.writeValueAsString(PaymentService.callbackData(p))).param("now", now).update();
	}

	@Scheduled(fixedDelay = 2000)
	void tick() {
		if (!props.workersEnabled()) {
			return;
		}
		try {
			runOnce();
		}
		catch (RuntimeException e) {
			log.error("callback outbox tick failed: {}", e.toString());
		}
	}

	public int runOnce() {
		List<Map<String, Object>> due = jdbc.sql("""
				UPDATE callback_outbox SET attempts = attempts + 1, locked_until = now() + interval '60 seconds', updated_at = now()
				WHERE id IN (SELECT id FROM callback_outbox WHERE status = 'PENDING' AND next_attempt_at <= now()
				  AND (locked_until IS NULL OR locked_until < now()) ORDER BY next_attempt_at LIMIT 20 FOR UPDATE SKIP LOCKED)
				RETURNING id, app_id, event, data::text AS data, attempts, created_at""").query().listOfRows();
		for (Map<String, Object> row : due) {
			UUID id = (UUID) row.get("id");
			int attempts = ((Number) row.get("attempts")).intValue();
			try {
				Map<String, Object> data = json.readValue((String) row.get("data"), new TypeReference<Map<String, Object>>() {
				});
				NotificationClient.CallbackResult r = notification.queueCallback(id, (UUID) row.get("app_id"), (String) row.get("event"), data);
				if (r != null && r.queued()) {
					finish(id, "SENT", null, null);
				}
				else {
					finish(id, "SKIPPED", r == null ? "no_answer" : r.reason(), null);
				}
			}
			catch (RuntimeException e) {
				Instant created = Times.instant(row.get("created_at"));
				Instant now = clock.instant();
				Duration wait = Duration.ofSeconds(30).multipliedBy(1L << Math.min(attempts - 1, 7));
				if (wait.compareTo(Duration.ofHours(1)) > 0) {
					wait = Duration.ofHours(1);
				}
				if (now.plus(wait).isAfter(created.plus(WINDOW))) {
					finish(id, "FAILED", null, e.getMessage());
					log.warn("callback {} given up after {} attempts: {}", id, attempts, e.getMessage());
				}
				else {
					jdbc.sql("UPDATE callback_outbox SET next_attempt_at = :next, locked_until = NULL, last_error = :err, updated_at = now() WHERE id = :id")
						.param("next", Timestamp.from(now.plus(wait))).param("err", truncate(e.getMessage())).param("id", id).update();
				}
			}
		}
		return due.size();
	}

	private void finish(UUID id, String status, String reason, String error) {
		jdbc.sql("UPDATE callback_outbox SET status = :s, skip_reason = :r, last_error = :e, locked_until = NULL, updated_at = now() WHERE id = :id")
			.param("s", status).param("r", reason).param("e", truncate(error)).param("id", id).update();
	}

	private static String truncate(String s) {
		return s == null ? null : s.length() <= 300 ? s : s.substring(0, 300);
	}

}
