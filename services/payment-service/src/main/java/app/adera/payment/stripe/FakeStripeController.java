package app.adera.payment.stripe;

import java.util.Map;

import app.adera.payment.common.ApiException;
import app.adera.payment.config.PaymentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * DEV only, fake provider only (PAYMENT_DEV_ENDPOINTS=true and no STRIPE_SECRET_KEY): plays the part of the Stripe payment sheet
 * on the phone, so tests can "enter" a test card. Never routed by the gateway (localhost port only).
 * <pre>
 * POST /dev/fake-stripe/payment-intents/{id}/confirm       {"paymentMethod": "pm_card_visa" | "4000000000000002" | ...}
 * POST /dev/fake-stripe/payment-intents/{id}/authenticate  {"pass": true}   (the 3-D Secure screen)
 * </pre>
 */
@RestController
@ConditionalOnProperty(prefix = "adera.payment", name = "dev-endpoints", havingValue = "true")
public class FakeStripeController {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FakeStripeController.class);

	/** Null when the real Stripe API is in use or this is not DEV: then these endpoints answer 404, as if they did not exist. */
	private final FakeStripeGateway gateway;

	public FakeStripeController(StripeGateway gateway, PaymentProperties props) {
		this.gateway = props.isDev() && gateway instanceof FakeStripeGateway fake ? fake : null;
		if (this.gateway == null) {
			log.warn("PAYMENT_DEV_ENDPOINTS=true is ignored: /dev/fake-stripe needs ADERA_ENV=dev and the fake provider (empty STRIPE_SECRET_KEY)");
		}
	}

	private FakeStripeGateway fake() {
		if (gateway == null) {
			throw ApiException.notFound();
		}
		return gateway;
	}

	@PostMapping("/dev/fake-stripe/payment-intents/{id}/confirm")
	public StripeGateway.Intent confirm(@PathVariable String id, @RequestBody Map<String, Object> body) {
		try {
			return fake().confirm(id, String.valueOf(body.get("paymentMethod")));
		}
		catch (StripeFailure e) {
			throw new ApiException(400, e.code());
		}
	}

	@PostMapping("/dev/fake-stripe/payment-intents/{id}/authenticate")
	public StripeGateway.Intent authenticate(@PathVariable String id, @RequestBody Map<String, Object> body) {
		try {
			return fake().authenticate(id, Boolean.TRUE.equals(body.get("pass")));
		}
		catch (StripeFailure e) {
			throw new ApiException(400, e.code());
		}
	}

}
