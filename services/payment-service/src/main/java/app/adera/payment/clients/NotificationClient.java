package app.adera.payment.clients;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.config.PaymentProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * notification-service owns ADERA-SIG-1 (partner keys come from registry-service, OUR private key lives there) and the signed
 * callback queue. We use its internal API instead of copying the scheme: one verifier, one key, one retry queue.
 */
@Component
public class NotificationClient {

	/** The answer of /internal/partner-signatures/verify: accepted with who is calling, or the status + error to answer. */
	public record Verdict(boolean accepted, Integer status, String error, UUID appId, String environment, String keyId, String slug,
			List<String> capabilities) {
	}

	public record ResponseSignature(String keyId, String timestamp, String signature) {
	}

	/** {@code queued=false} with a reason (unknown_app, no_callback_url): nothing to deliver, and retrying would not change that. */
	public record CallbackResult(boolean queued, String reason) {
	}

	private final RestClient client;

	public NotificationClient(PaymentProperties props, RestClient.Builder builder) {
		this.client = builder.baseUrl(props.notificationUrl()).defaultHeaders(h -> {
			if (!props.internalSecret().isEmpty()) {
				h.set("X-Internal-Secret", props.internalSecret());
			}
		}).build();
	}

	public Verdict verify(String keyId, String timestamp, String signature, String method, String pathAndQuery, String bodySha256, String clientIp) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("keyId", keyId);
		body.put("timestamp", timestamp);
		body.put("signature", signature);
		body.put("method", method);
		body.put("pathAndQuery", pathAndQuery);
		body.put("bodySha256", bodySha256);
		body.put("clientIp", clientIp);
		return post("/internal/partner-signatures/verify", body, Verdict.class);
	}

	public ResponseSignature signResponse(int status, String bodySha256, String requestSignature) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("status", status);
		body.put("bodySha256", bodySha256);
		body.put("requestSignature", requestSignature);
		return post("/internal/partner-signatures/sign-response", body, ResponseSignature.class);
	}

	public CallbackResult queueCallback(UUID id, UUID appId, String event, Map<String, Object> data) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("id", id);
		body.put("appId", appId);
		body.put("event", event);
		body.put("data", data);
		return post("/internal/partner-callbacks", body, CallbackResult.class);
	}

	private <T> T post(String path, Map<String, Object> body, Class<T> type) {
		try {
			return client.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body).exchange((req, res) -> {
				if (!res.getStatusCode().is2xxSuccessful()) {
					throw new UpstreamUnavailableException("notification-service answered " + res.getStatusCode().value() + " on " + path, null);
				}
				return res.bodyTo(type);
			});
		}
		catch (RestClientException e) {
			throw new UpstreamUnavailableException("cannot reach notification-service", e);
		}
	}

}
