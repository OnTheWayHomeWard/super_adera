package app.adera.payment.payment;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;

import app.adera.payment.common.ApiException;
import app.adera.payment.config.PaymentProperties;
import app.adera.payment.payout.PayoutAccountService;
import app.adera.payment.stripe.StripeFailure;
import app.adera.payment.stripe.StripeGateway;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stripe's two event destinations (public, through the gateway). The Stripe-Signature header is checked (HMAC-SHA256 over the exact
 * body, 5 minute tolerance) with Stripe's own library; without a configured secret every call is refused.
 * <ul>
 * <li>{@code POST /webhooks/stripe}, secret STRIPE_WEBHOOK_SECRET: v1 snapshot events, payment_intent.* (and account.updated).</li>
 * <li>{@code POST /webhooks/stripe/accounts}, secret STRIPE_CONNECT_WEBHOOK_SECRET: v2 thin events about our connected accounts
 * (v2.core.account[configuration.recipient].capability_status_updated and the other v2.core.account events); the account is
 * {@code related_object.id}.</li>
 * </ul>
 * The event only says "look again": the PaymentIntent (or account) is re-read from Stripe and that is applied.
 * Events are handled once (stripe_event); a temporary failure answers 500 so Stripe retries.
 */
@RestController
public class StripeWebhookController {

	private static final Logger log = LoggerFactory.getLogger(StripeWebhookController.class);
	static final long TOLERANCE_SECONDS = 300;

	private final PaymentProperties props;
	private final PaymentService payments;
	private final PayoutAccountService accounts;
	private final StripeGateway stripe;
	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final Clock clock;

	public StripeWebhookController(PaymentProperties props, PaymentService payments, PayoutAccountService accounts, StripeGateway stripe, JdbcClient jdbc,
			JsonMapper json, Clock clock) {
		this.props = props;
		this.payments = payments;
		this.accounts = accounts;
		this.stripe = stripe;
		this.jdbc = jdbc;
		this.json = json;
		this.clock = clock;
	}

	@PostMapping("/webhooks/stripe")
	public ResponseEntity<Map<String, Object>> receive(@RequestHeader(value = "Stripe-Signature", required = false) String signature,
			@RequestBody(required = false) byte[] raw) {
		return handle(signature, raw, props.stripeWebhookSecret());
	}

	@PostMapping("/webhooks/stripe/accounts")
	public ResponseEntity<Map<String, Object>> receiveAccounts(@RequestHeader(value = "Stripe-Signature", required = false) String signature,
			@RequestBody(required = false) byte[] raw) {
		return handle(signature, raw, props.stripeConnectWebhookSecret());
	}

	private ResponseEntity<Map<String, Object>> handle(String signature, byte[] raw, String secret) {
		if (secret.isEmpty()) {
			throw new ApiException(503, "webhook_not_configured");
		}
		String payload = raw == null ? "" : new String(raw, StandardCharsets.UTF_8);
		if (signature == null || signature.isBlank()) {
			throw new ApiException(400, "missing_signature");
		}
		try {
			Webhook.Signature.verifyHeader(payload, signature, secret, TOLERANCE_SECONDS);
		}
		catch (SignatureVerificationException e) {
			log.warn("stripe webhook: bad signature ({})", e.getMessage());
			throw new ApiException(400, "invalid_signature");
		}
		JsonNode event;
		try {
			event = json.readTree(payload);
		}
		catch (RuntimeException e) {
			throw new ApiException(400, "invalid_request");
		}
		String id = event.path("id").asString("");
		String type = event.path("type").asString("");
		JsonNode object = event.path("data").path("object");
		// a v2 thin event names its object (related_object) instead of carrying it
		String objectId = !object.path("id").asString("").isEmpty() ? object.path("id").asString("") : event.path("related_object").path("id").asString("");
		if (id.isEmpty() || type.isEmpty()) {
			throw new ApiException(400, "invalid_request");
		}
		if (jdbc.sql("SELECT count(*) FROM stripe_event WHERE id = :id").param("id", id).query(Integer.class).single() > 0) {
			return ResponseEntity.ok(Map.of("received", true, "duplicate", true));
		}
		try {
			if (type.startsWith("payment_intent.") && !objectId.isEmpty()) {
				payments.findByIntent(objectId).ifPresentOrElse(
						p -> payments.applyIntent(p.id(), stripe.retrievePaymentIntent(objectId), PaymentStateMachine.Source.OBSERVED),
						() -> log.info("stripe webhook {}: no payment for intent {}", type, objectId));
			}
			else if (("account.updated".equals(type) || type.startsWith("v2.core.account")) && objectId.startsWith("acct_")) {
				accounts.refreshByStripeId(objectId);
			}
		}
		catch (StripeFailure e) {
			log.warn("stripe webhook {}: {}; Stripe will retry", id, e.getMessage());
			return ResponseEntity.status(500).body(Map.of("error", "retry_later"));
		}
		jdbc.sql("INSERT INTO stripe_event (id, type, object_id, received_at) VALUES (:id, :t, :o, :now) ON CONFLICT DO NOTHING")
			.param("id", id).param("t", type.length() > 80 ? type.substring(0, 80) : type).param("o", objectId.isEmpty() ? null : objectId)
			.param("now", Timestamp.from(clock.instant())).update();
		return ResponseEntity.ok(Map.of("received", true));
	}

}
