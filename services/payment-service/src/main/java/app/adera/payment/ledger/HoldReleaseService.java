package app.adera.payment.ledger;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves a payment's net amount from pending to available once its holding period is over (available_at). Runs as a daily job
 * (PAYMENT_RELEASE_CRON) and also on read: before balances are shown or a withdrawal is checked, that app's due payments are
 * released, so nobody waits for the job. Each payment is released in its own transaction under the app's ledger lock, exactly
 * once (released_at, and a unique journal per payment and kind).
 */
@Service
public class HoldReleaseService {

	private static final Logger log = LoggerFactory.getLogger(HoldReleaseService.class);

	private final JdbcClient jdbc;
	private final LedgerService ledger;
	private final TransactionTemplate tx;
	private final PaymentProperties props;
	private final Clock clock;

	public HoldReleaseService(JdbcClient jdbc, LedgerService ledger, TransactionTemplate tx, PaymentProperties props, Clock clock) {
		this.jdbc = jdbc;
		this.ledger = ledger;
		this.tx = tx;
		this.props = props;
		this.clock = clock;
	}

	@Scheduled(cron = "${adera.payment.release-cron:0 15 0 * * *}", zone = "UTC")
	void daily() {
		if (!props.workersEnabled()) {
			return;
		}
		try {
			int n = releaseDue(null);
			log.info("hold release job: {} payment(s) released", n);
		}
		catch (RuntimeException e) {
			log.error("hold release job failed: {}", e.toString());
		}
	}

	/** Releases what is due now, for these apps (null = all). Returns how many payments were released. */
	public int releaseDue(Collection<UUID> appIds) {
		if (appIds != null && appIds.isEmpty()) {
			return 0;
		}
		Timestamp now = Timestamp.from(clock.instant());
		List<UUID> due = (appIds == null
				? jdbc.sql("SELECT id FROM payment WHERE status = 'SUCCEEDED' AND released_at IS NULL AND available_at <= :now ORDER BY available_at LIMIT 5000")
					.param("now", now)
				: jdbc.sql("""
						SELECT id FROM payment WHERE status = 'SUCCEEDED' AND released_at IS NULL AND available_at <= :now AND app_id IN (:apps)
						ORDER BY available_at LIMIT 5000""").param("now", now).param("apps", appIds))
			.query(UUID.class).list();
		int released = 0;
		for (UUID id : due) {
			Boolean done = tx.execute(status -> release(id, false));
			if (Boolean.TRUE.equals(done)) {
				released++;
			}
		}
		return released;
	}

	/**
	 * Releases one payment now, whatever its available_at (staff "release now" in the dev stack); false if it was not pending.
	 * Must run in a transaction.
	 */
	public boolean release(UUID paymentId, boolean ignoreDate) {
		return release(paymentId, ignoreDate, ignoreDate ? "released early" : "holding period over");
	}

	/** {@link #release(UUID, boolean)} with the ledger memo to record. Must run in a transaction. */
	public boolean release(UUID paymentId, boolean ignoreDate, String memo) {
		Map<String, Object> p = jdbc.sql("""
				SELECT app_id, currency, net, available_at FROM payment
				WHERE id = :id AND status = 'SUCCEEDED' AND released_at IS NULL FOR UPDATE""").param("id", paymentId).query().listOfRows().stream()
			.findFirst().orElse(null);
		if (p == null) {
			return false;
		}
		Instant now = clock.instant();
		if (!ignoreDate && app.adera.payment.common.Times.instant(p.get("available_at")).isAfter(now)) {
			return false;
		}
		ledger.holdReleased(paymentId, (UUID) p.get("app_id"), (String) p.get("currency"), ((Number) p.get("net")).longValue(),
				memo);
		jdbc.sql("UPDATE payment SET released_at = :now, available_at = LEAST(available_at, :now), updated_at = :now WHERE id = :id")
			.param("now", Timestamp.from(now)).param("id", paymentId).update();
		return true;
	}

}
