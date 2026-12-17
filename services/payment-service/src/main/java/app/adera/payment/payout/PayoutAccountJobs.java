package app.adera.payment.payout;

import app.adera.payment.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every 10 minutes: re-reads from Stripe the connected accounts still onboarding, so an account whose transfers Stripe activated is
 * approved (and paid out to) even when the partner never came back to the portal and a webhook was missed.
 */
@Component
public class PayoutAccountJobs {

	private static final Logger log = LoggerFactory.getLogger(PayoutAccountJobs.class);

	private final PayoutAccountService accounts;
	private final PaymentProperties props;

	public PayoutAccountJobs(PayoutAccountService accounts, PaymentProperties props) {
		this.accounts = accounts;
		this.props = props;
	}

	@Scheduled(fixedDelayString = "${adera.payment.account-check-ms:600000}", initialDelay = 60_000)
	void tick() {
		if (!props.workersEnabled() || props.fakeStripe()) {
			return;
		}
		refreshOnboarding();
	}

	public int refreshOnboarding() {
		int n = 0;
		for (String id : accounts.stillOnboarding()) {
			try {
				accounts.refreshByStripeId(id);
				n++;
			}
			catch (RuntimeException e) {
				log.warn("payout account {}: periodic Stripe check failed: {}", id, e.toString());
			}
		}
		return n;
	}

}
