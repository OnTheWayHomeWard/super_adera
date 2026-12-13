package app.adera.payment.stripe;

import app.adera.payment.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Picks the card provider: the real Stripe API when STRIPE_SECRET_KEY is set, otherwise the in-memory fake. The startup log says which. */
@Configuration(proxyBeanMethods = false)
public class StripeConfig {

	private static final Logger log = LoggerFactory.getLogger(StripeConfig.class);

	@Bean
	StripeGateway stripeGateway(PaymentProperties props) {
		if (props.fakeStripe()) {
			if (!props.isDev()) {
				throw new IllegalStateException("STRIPE_SECRET_KEY is empty: the fake card provider is only allowed with ADERA_ENV=dev");
			}
			log.warn("PAYMENTS: STRIPE_SECRET_KEY is empty -> FAKE card provider (in memory, nothing leaves the machine; no real or test charges). "
					+ "devEndpoints={}", props.devEndpoints());
			return new FakeStripeGateway();
		}
		log.warn("PAYMENTS: Stripe API in {} mode (key {}...), webhook secret {}, publishable key {}", props.stripeTestMode() ? "TEST" : "LIVE",
				props.stripeSecretKey().substring(0, 8), props.stripeWebhookSecret().isEmpty() ? "NOT SET (webhooks refused)" : "set",
				props.stripePublishableKey().isEmpty() ? "not set" : "set");
		return new StripeSdkGateway(props.stripeSecretKey());
	}

}
