package app.adera.payment.payout.local;

import app.adera.payment.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Picks the local (ETB) payout provider from LOCAL_PAYOUT_PROVIDER. An unknown name stops the service at startup. */
@Configuration(proxyBeanMethods = false)
public class LocalPayoutConfig {

	private static final Logger log = LoggerFactory.getLogger(LocalPayoutConfig.class);

	@Bean
	LocalPayoutProvider localPayoutProvider(PaymentProperties props) {
		return switch (props.localPayoutProvider()) {
			case "placeholder" -> {
				log.warn("PAYOUTS: local (ETB) payout provider = placeholder: automatic ETB payouts wait for staff to pay by hand (PENDING_MANUAL)");
				yield new PlaceholderLocalPayoutProvider();
			}
			default -> throw new IllegalStateException("LOCAL_PAYOUT_PROVIDER '" + props.localPayoutProvider() + "' is unknown (known: placeholder)");
		};
	}

}
