package app.adera.payment.clients;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.payment.common.TtlCache;
import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.config.PaymentProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** registry-service's internal API: an app's payment settings (what staff allowed) and how to show it. Cached 15 seconds. */
@Component
public class RegistryClient {

	/** {@code allowedCurrencies} empty = the app may not take payments in any currency. Amount limits null = no limit. */
	public record AppPaymentInfo(UUID appId, String slug, String status, Map<String, String> name, String logoUrl, List<String> allowedCurrencies,
			boolean allowHold, Long minAmountMinor, Long maxAmountMinor) {

		public String displayName() {
			if (name == null || name.isEmpty()) {
				return slug;
			}
			return name.getOrDefault("en", name.values().iterator().next());
		}

		public List<String> currencies() {
			return allowedCurrencies == null ? List.of() : allowedCurrencies;
		}

	}

	private final RestClient client;
	private final TtlCache<UUID, AppPaymentInfo> cache = new TtlCache<>(Duration.ofSeconds(15));

	public RegistryClient(PaymentProperties props, RestClient.Builder builder) {
		this.client = builder.baseUrl(props.registryUrl()).defaultHeaders(h -> {
			if (!props.internalSecret().isEmpty()) {
				h.set("X-Internal-Secret", props.internalSecret());
			}
		}).build();
	}

	public Optional<AppPaymentInfo> app(UUID appId) {
		return cache.get(appId, id -> {
			try {
				AppPaymentInfo info = client.get().uri("/internal/apps/{id}/payment-settings", id).exchange((req, res) -> {
					if (res.getStatusCode().value() == 404) {
						return null;
					}
					if (!res.getStatusCode().is2xxSuccessful()) {
						throw new UpstreamUnavailableException("registry answered " + res.getStatusCode().value(), null);
					}
					return res.bodyTo(AppPaymentInfo.class);
				});
				return Optional.ofNullable(info);
			}
			catch (RestClientException e) {
				throw new UpstreamUnavailableException("cannot reach registry-service", e);
			}
		});
	}

	public void clearCache() {
		cache.clear();
	}

}
