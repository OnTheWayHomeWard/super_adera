package app.adera.payment.payment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.auth.PartnerCaller;
import app.adera.payment.common.ApiException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The mini app backend API ({@code /v1/payments}, ADERA-SIG-1 signed requests and signed answers). */
@RestController
@RequestMapping("/v1/payments")
public class PartnerPaymentController {

	private final PaymentService payments;

	public PartnerPaymentController(PaymentService payments) {
		this.payments = payments;
	}

	/**
	 * Ask a user to pay. 201 CREATED (open the paymentId in the super app), 200 for a repeat of the same request (same idempotencyKey,
	 * same body), or 400 invalid / currency_not_allowed / amount_below_minimum / amount_above_maximum, 403 capability_not_granted /
	 * provider_disabled, 409 idempotency_key_reused, 422 user_unreachable, 503 payments_disabled or try again.
	 */
	@PostMapping
	public ResponseEntity<Map<String, Object>> create(@RequestAttribute(PartnerCaller.ATTR) PartnerCaller caller, @RequestBody Map<String, Object> body) {
		PaymentService.Created created = payments.create(caller, body);
		PaymentService.Payment p = created.payment();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("paymentId", p.id());
		out.put("status", p.status());
		out.put("amount", p.amount());
		out.put("currency", p.currency());
		out.put("expiresAt", p.expiresAt());
		if (created.status() == 200) {
			out.put("replayed", true);
		}
		return ResponseEntity.status(created.status()).body(out);
	}

	@GetMapping("/{paymentId}")
	public Map<String, Object> get(@RequestAttribute(PartnerCaller.ATTR) PartnerCaller caller, @PathVariable String paymentId) {
		UUID id;
		try {
			id = UUID.fromString(paymentId);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
		return PaymentService.partnerView(payments.find(id).filter(p -> p.appId().equals(caller.appId())).orElseThrow(ApiException::notFound));
	}

}
