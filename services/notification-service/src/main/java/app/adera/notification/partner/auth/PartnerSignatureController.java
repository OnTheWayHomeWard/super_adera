package app.adera.notification.partner.auth;

import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import app.adera.notification.partner.ApiException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * ADERA-SIG-1 for other Adera services that serve part of the partner API (payment-service serves {@code /v1/payments}), so the
 * scheme, the partner keys and OUR private key stay in one place. Internal secret only; never routed by the gateway.
 * <ul>
 * <li>{@code POST /internal/partner-signatures/verify}: runs exactly the checks {@link PartnerAuthFilter} runs for our own
 * {@code /v1/**} ({@link PartnerRequestVerifier}) on a request the caller received. The caller sends the hash of the body it
 * read, never the body. Always 200: {@code accepted} true with who is calling, or false with the status and error code to answer.</li>
 * <li>{@code POST /internal/partner-signatures/sign-response}: our signature over the caller's response (bound to the request
 * signature it answers, like {@link ResponseSigningFilter}), so partners verify every /v1 answer with the same JWKS key.</li>
 * </ul>
 * Only {@code /v1/} paths can be verified, and only the response form can be signed: this cannot be used to sign arbitrary text.
 */
@RestController
public class PartnerSignatureController {

	private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
	private static final Pattern PATH = Pattern.compile("^/v1/[A-Za-z0-9._~!$&'()*+,;=:@/%?-]{1,1000}$");

	private final PartnerRequestVerifier verifier;
	private final SigningKeyHolder keys;

	public PartnerSignatureController(PartnerRequestVerifier verifier, SigningKeyHolder keys) {
		this.verifier = verifier;
		this.keys = keys;
	}

	@PostMapping("/internal/partner-signatures/verify")
	public Map<String, Object> verify(@RequestBody Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		String method = body.get("method") instanceof String s && METHODS.contains(s.toUpperCase()) ? s.toUpperCase() : null;
		if (method == null) {
			errors.put("method", "must be GET, POST, PUT, PATCH or DELETE");
		}
		String path = body.get("pathAndQuery") instanceof String s && PATH.matcher(s).matches() ? s : null;
		if (path == null) {
			errors.put("pathAndQuery", "required: the /v1/ path as received, with ?query if any");
		}
		String bodyHash = sha256(body.get("bodySha256"));
		if (bodyHash == null) {
			errors.put("bodySha256", "required: base64 SHA-256 of the request body");
		}
		String clientIp = body.get("clientIp") instanceof String s && !s.isBlank() && s.length() <= 64 ? s.trim() : null;
		if (clientIp == null) {
			errors.put("clientIp", "required: the caller's address");
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		PartnerRequestVerifier.Verdict verdict = verifier.verify(str(body.get("keyId")), str(body.get("timestamp")), str(body.get("signature")), method, path,
				bodyHash, clientIp);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("accepted", verdict.accepted());
		if (!verdict.accepted()) {
			out.put("status", verdict.status());
			out.put("error", verdict.error());
			return out;
		}
		PartnerContext ctx = verdict.context();
		out.put("appId", ctx.appId());
		out.put("environment", ctx.environment());
		out.put("keyId", ctx.keyId());
		out.put("slug", ctx.slug());
		out.put("capabilities", new TreeSet<>(ctx.capabilities()));
		return out;
	}

	@PostMapping("/internal/partner-signatures/sign-response")
	public Map<String, Object> signResponse(@RequestBody Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		int status = body.get("status") instanceof Integer i && i >= 100 && i <= 599 ? i : 0;
		if (status == 0) {
			errors.put("status", "required: the HTTP status of the response (100-599)");
		}
		String bodyHash = sha256(body.get("bodySha256"));
		if (bodyHash == null) {
			errors.put("bodySha256", "required: base64 SHA-256 of the response body");
		}
		Object requestSignature = body.get("requestSignature");
		if (requestSignature != null && !(requestSignature instanceof String s && s.length() <= 2048)) {
			errors.put("requestSignature", "must be the X-Adera-Signature of the request (or null)");
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		String timestamp = String.valueOf(Instant.now().getEpochSecond());
		String canonical = Signatures.canonicalResponseWithHash(timestamp, status, bodyHash, requestSignature == null ? "" : ((String) requestSignature).trim());
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("keyId", keys.keyId());
		out.put("timestamp", timestamp);
		out.put("signature", keys.sign(canonical));
		return out;
	}

	/** A base64 SHA-256 (32 bytes), normalised to standard base64 with padding; null if it is not one. */
	private static String sha256(Object value) {
		if (!(value instanceof String s) || s.length() > 64) {
			return null;
		}
		try {
			byte[] raw = Base64.getDecoder().decode(s.trim());
			return raw.length == 32 ? Base64.getEncoder().encodeToString(raw) : null;
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static String str(Object value) {
		return value instanceof String s ? s : null;
	}

}
