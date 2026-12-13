package app.adera.payment.payment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The super app ({@code /api/v1/payments}, signed-in user via the gateway): show the payment, open the Stripe payment sheet, and
 * report back when it closes. Only the user the mini app named can see or pay a payment; for anyone else it does not exist (404).
 */
@RestController
@RequestMapping("/api/v1/payments")
public class UserPaymentController {

	private final PaymentService payments;

	public UserPaymentController(PaymentService payments) {
		this.payments = payments;
	}

	@GetMapping("/{paymentId}")
	public Map<String, Object> get(@RequestHeader("X-User-Id") UUID userId, @PathVariable UUID paymentId) {
		return payments.userView(payments.forUser(paymentId, userId));
	}

	/** {provider: "stripe", publishableKey, clientSecret, paymentIntentId, amount, currency}: feed it to the Stripe payment sheet. */
	@PostMapping("/{paymentId}/checkout")
	public Map<String, Object> checkout(@RequestHeader("X-User-Id") UUID userId, @PathVariable UUID paymentId,
			@RequestBody(required = false) Map<String, Object> body) {
		PaymentService.Checkout c = payments.checkout(paymentId, userId, body);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("provider", "stripe");
		out.put("publishableKey", c.publishableKey());
		out.put("clientSecret", c.clientSecret());
		out.put("paymentIntentId", c.paymentIntentId());
		out.put("amount", c.amount());
		out.put("currency", c.currency());
		return out;
	}

	/** Call when the payment sheet closes (paid, failed or cancelled): the answer is what Stripe says, not what the phone saw. */
	@PostMapping("/{paymentId}/confirm")
	public Map<String, Object> confirm(@RequestHeader("X-User-Id") UUID userId, @PathVariable UUID paymentId) {
		PaymentService.Payment p = payments.confirm(paymentId, userId);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("paymentId", p.id());
		out.put("status", p.status());
		out.put("failureCode", p.failureCode());
		out.put("failureMessage", p.failureMessage());
		out.put("cardBrand", p.cardBrand());
		out.put("cardLast4", p.cardLast4());
		return out;
	}

}
