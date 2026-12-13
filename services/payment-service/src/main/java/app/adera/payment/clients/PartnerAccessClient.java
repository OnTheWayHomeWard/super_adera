package app.adera.payment.clients;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import app.adera.payment.common.TtlCache;
import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.config.PaymentProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * partner-service's {@code GET /internal/partner-access/{memberId}}: which partner a portal user belongs to and their role per app.
 * Cached 30 seconds (the contract's ceiling): a removed member or a changed role bites within that time; forward-auth at the
 * gateway already refuses removed members and suspended partners at once.
 */
@Component
public class PartnerAccessClient {

	public record AppRole(UUID appId, String role) {
	}

	/** {@code name} is optional (not in the first version of the contract). */
	public record Access(UUID memberId, UUID partnerId, String partnerStatus, String kycStatus, boolean owner, List<AppRole> apps, String name) {

		public List<AppRole> appsOrEmpty() {
			return apps == null ? List.of() : apps;
		}

	}

	private final RestClient client;
	private final TtlCache<UUID, Access> cache = new TtlCache<>(Duration.ofSeconds(30));

	public PartnerAccessClient(PaymentProperties props, RestClient.Builder builder) {
		this.client = builder.baseUrl(props.partnerServiceUrl()).defaultHeaders(h -> {
			if (!props.internalSecret().isEmpty()) {
				h.set("X-Internal-Secret", props.internalSecret());
			}
		}).build();
	}

	public Optional<Access> access(UUID memberId) {
		return cache.get(memberId, id -> {
			try {
				Access access = client.get().uri("/internal/partner-access/{id}", id).exchange((req, res) -> {
					if (res.getStatusCode().value() == 404) {
						return null;
					}
					if (!res.getStatusCode().is2xxSuccessful()) {
						throw new UpstreamUnavailableException("partner-service answered " + res.getStatusCode().value(), null);
					}
					return res.bodyTo(Access.class);
				});
				return Optional.ofNullable(access);
			}
			catch (RestClientException e) {
				throw new UpstreamUnavailableException("cannot reach partner-service", e);
			}
		});
	}

	public void clearCache() {
		cache.clear();
	}

}
