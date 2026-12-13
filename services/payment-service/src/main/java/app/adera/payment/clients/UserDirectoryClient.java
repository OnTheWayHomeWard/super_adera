package app.adera.payment.clients;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.config.PaymentProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** user-service's internal API: which user is behind an app's pseudonymous id (u_p_...). */
@Component
public class UserDirectoryClient {

	private final RestClient client;

	public UserDirectoryClient(PaymentProperties props, RestClient.Builder builder) {
		this.client = builder.baseUrl(props.userServiceUrl()).defaultHeaders(h -> {
			if (!props.internalSecret().isEmpty()) {
				h.set("X-Internal-Secret", props.internalSecret());
			}
		}).build();
	}

	public Optional<UUID> resolve(UUID appId, String alias) {
		try {
			Map<?, ?> body = client.get().uri(u -> u.path("/internal/aliases/resolve").queryParam("appId", appId).queryParam("alias", alias).build())
				.exchange((req, res) -> {
					if (res.getStatusCode().value() == 404) {
						return null;
					}
					if (!res.getStatusCode().is2xxSuccessful()) {
						throw new UpstreamUnavailableException("user-service answered " + res.getStatusCode().value(), null);
					}
					return res.bodyTo(Map.class);
				});
			return body == null ? Optional.empty() : Optional.of(UUID.fromString(String.valueOf(body.get("userId"))));
		}
		catch (RestClientException e) {
			throw new UpstreamUnavailableException("cannot reach user-service", e);
		}
	}

}
