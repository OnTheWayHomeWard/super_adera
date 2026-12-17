package app.adera.payment.config;

import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Everything payment-service reads from the environment (see application.yml for the variable names).
 *
 * @param stripeSecretKey empty = the FAKE provider (nothing leaves the machine); a live key ({@code sk_live_}) is refused unless
 *        {@code allowLiveKeys} is on, so a test setup can never take real money by mistake
 * @param stripeConnectWebhookSecret the signing secret of the second Stripe destination: thin v2 events about connected accounts
 *        (v2.core.account[...]), sent to /webhooks/stripe/accounts; empty = those are refused (the periodic check still runs)
 * @param localPayoutProvider LOCAL_PAYOUT_PROVIDER: who pays ETB payouts to banks; only {@code placeholder} (staff pay by hand) today
 * @param devEndpoints {@code /dev/fake-stripe/**} (drive the fake provider: enter a test card) - only with the fake provider in DEV
 */
@ConfigurationProperties(prefix = "adera.payment")
public record PaymentProperties(
		@DefaultValue("dev") String environment,
		@DefaultValue("true") boolean workersEnabled,
		@DefaultValue("") String gatewaySecret,
		@DefaultValue("") String internalSecret,
		@DefaultValue("http://localhost:8087") String registryUrl,
		@DefaultValue("http://localhost:8086") String userServiceUrl,
		@DefaultValue("http://localhost:8085") String notificationUrl,
		@DefaultValue("http://localhost:8084") String partnerServiceUrl,
		@DefaultValue("") String stripeSecretKey,
		@DefaultValue("") String stripeWebhookSecret,
		@DefaultValue("") String stripeConnectWebhookSecret,
		@DefaultValue("") String stripePublishableKey,
		@DefaultValue("false") boolean allowLiveKeys,
		@DefaultValue("false") boolean devEndpoints,
		@DefaultValue("30") int paymentTtlMinutes,
		@DefaultValue("48") int changedAccountWaitHours,
		@DefaultValue("http://127.0.0.1:9080/partners") String portalUrl,
		@DefaultValue("US") String stripeConnectCountry,
		@DefaultValue("placeholder") String localPayoutProvider) {

	public PaymentProperties {
		String e = environment == null ? "" : environment.trim().toUpperCase(Locale.ROOT);
		if (!e.equals("DEV") && !e.equals("PROD")) {
			throw new IllegalStateException("ADERA_ENV must be dev or prod, got '" + environment + "'");
		}
		environment = e;
		localPayoutProvider = localPayoutProvider == null || localPayoutProvider.isBlank() ? "placeholder" : localPayoutProvider.trim().toLowerCase(Locale.ROOT);
		stripeSecretKey = stripeSecretKey == null ? "" : stripeSecretKey.trim();
		stripeWebhookSecret = stripeWebhookSecret == null ? "" : stripeWebhookSecret.trim();
		stripeConnectWebhookSecret = stripeConnectWebhookSecret == null ? "" : stripeConnectWebhookSecret.trim();
		stripePublishableKey = stripePublishableKey == null ? "" : stripePublishableKey.trim();
		if (!stripeSecretKey.isEmpty() && !stripeSecretKey.startsWith("sk_test_") && !stripeSecretKey.startsWith("rk_test_") && !allowLiveKeys) {
			throw new IllegalStateException("STRIPE_SECRET_KEY is not a TEST key (sk_test_...). Live keys need PAYMENT_ALLOW_LIVE_KEYS=true.");
		}
	}

	public boolean isDev() {
		return "DEV".equals(environment);
	}

	public boolean fakeStripe() {
		return stripeSecretKey.isEmpty();
	}

	public boolean stripeTestMode() {
		return stripeSecretKey.startsWith("sk_test_") || stripeSecretKey.startsWith("rk_test_");
	}

}
