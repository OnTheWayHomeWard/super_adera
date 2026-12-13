package app.adera.payment.payment;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import app.adera.payment.config.PaymentProperties;
import app.adera.payment.stripe.StripeFailure;
import app.adera.payment.stripe.StripeGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Background care of open payments. Expiry: a payment nobody completed before expiresAt becomes EXPIRED (its intent canceled; if
 * Stripe took the money meanwhile, that wins). Reconcile: payments waiting on Stripe (PROCESSING, REQUIRES_ACTION) are re-read
 * every couple of minutes, so a missed webhook never leaves one hanging.
 */
@Component
public class PaymentJobs {

	private static final Logger log = LoggerFactory.getLogger(PaymentJobs.class);

	private final JdbcClient jdbc;
	private final PaymentService payments;
	private final StripeGateway stripe;
	private final PaymentProperties props;
	private final Clock clock;

	public PaymentJobs(JdbcClient jdbc, PaymentService payments, StripeGateway stripe, PaymentProperties props, Clock clock) {
		this.jdbc = jdbc;
		this.payments = payments;
		this.stripe = stripe;
		this.props = props;
		this.clock = clock;
	}

	@Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
	void tick() {
		if (!props.workersEnabled()) {
			return;
		}
		try {
			expireDue();
			reconcile();
		}
		catch (RuntimeException e) {
			log.error("payment jobs failed: {}", e.toString());
		}
	}

	public int expireDue() {
		List<UUID> due = jdbc.sql("SELECT id FROM payment WHERE status IN ('CREATED', 'REQUIRES_ACTION') AND expires_at <= :now ORDER BY expires_at LIMIT 200")
			.param("now", Timestamp.from(clock.instant())).query(UUID.class).list();
		int n = 0;
		for (UUID id : due) {
			try {
				payments.expire(id);
				n++;
			}
			catch (StripeFailure e) {
				log.warn("payment {}: expiry postponed ({})", id, e.getMessage());
			}
		}
		return n;
	}

	public int reconcile() {
		List<UUID> waiting = jdbc.sql("""
				SELECT id FROM payment WHERE status IN ('PROCESSING', 'REQUIRES_ACTION') AND provider_intent_id IS NOT NULL AND updated_at <= :before
				ORDER BY updated_at LIMIT 200""").param("before", Timestamp.from(clock.instant().minus(Duration.ofMinutes(1)))).query(UUID.class).list();
		int n = 0;
		for (UUID id : waiting) {
			PaymentService.Payment p = payments.find(id).orElseThrow();
			try {
				payments.applyIntent(id, stripe.retrievePaymentIntent(p.providerIntentId()), PaymentStateMachine.Source.OBSERVED);
				jdbc.sql("UPDATE payment SET updated_at = :now WHERE id = :id AND status IN ('PROCESSING', 'REQUIRES_ACTION')")
					.param("now", Timestamp.from(clock.instant())).param("id", id).update();
				n++;
			}
			catch (StripeFailure e) {
				log.warn("payment {}: reconcile failed ({})", id, e.getMessage());
			}
		}
		return n;
	}

}
