package app.adera.payment.payout;

import app.adera.payment.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every minute: automatic payouts whose next attempt is due are sent again (unreachable provider) or re-armed and sent (refused),
 * then the sweep pays out payments whose money now has somewhere to go (an account approved meanwhile, the switch turned back on,
 * the 48-hour wait of a changed account over, partner-service back after an outage).
 */
@Component
public class AutoPayoutJobs {

	private static final Logger log = LoggerFactory.getLogger(AutoPayoutJobs.class);

	private final AutoPayoutService payouts;
	private final PaymentProperties props;

	public AutoPayoutJobs(AutoPayoutService payouts, PaymentProperties props) {
		this.payouts = payouts;
		this.props = props;
	}

	@Scheduled(fixedDelayString = "${adera.payment.payout-job-ms:60000}", initialDelay = 45_000)
	void tick() {
		if (!props.workersEnabled()) {
			return;
		}
		try {
			int retried = payouts.retryDue();
			int swept = payouts.sweep(null);
			if (retried + swept > 0) {
				log.info("payout job: {} payout(s) retried, {} started by the sweep", retried, swept);
			}
		}
		catch (RuntimeException e) {
			log.error("payout job failed: {}", e.toString());
		}
	}

}
