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

	/** The partner company as partner-service describes it (country: ISO 3166-1 alpha-2). */
	public record Company(String legalName, String tradeName, String country) {

		/** What the company is called in public: the trade name, else the legal name. */
		public String displayName() {
			return tradeName != null && !tradeName.isBlank() ? tradeName : legalName;
		}

	}

	/** {@code name}, {@code email} and {@code company} are optional (not in the first version of the contract). */
	public record Access(UUID memberId, UUID partnerId, String partnerStatus, String kycStatus, boolean owner, List<AppRole> apps, String name, String email,
			Company company) {

		public Access(UUID memberId, UUID partnerId, String partnerStatus, String kycStatus, boolean owner, List<AppRole> apps, String name) {
			this(memberId, partnerId, partnerStatus, kycStatus, owner, apps, name, null, null);
		}

		public List<AppRole> appsOrEmpty() {
			return apps == null ? List.of() : apps;
		}

	}

	/** Which partner runs an app, and whether it may be paid: ACTIVE and KYC VERIFIED. All but appId null when no partner runs it. */
	public record AppPartner(UUID appId, UUID partnerId, String partnerStatus, String kycStatus) {

		public boolean payable() {
			return partnerId != null && "ACTIVE".equals(partnerStatus) && "VERIFIED".equals(kycStatus);
		}

	}

	private final RestClient client;
	private final TtlCache<UUID, Access> cache = new TtlCache<>(Duration.ofSeconds(30));
	private final TtlCache<UUID, AppPartner> appCache = new TtlCache<>(Duration.ofSeconds(30));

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

	/** partner-service's {@code GET /internal/app-partner/{appId}}, cached 30 seconds. Empty when no partner runs the app. */
	public Optional<AppPartner> appPartner(UUID appId) {
		return appCache.get(appId, id -> {
			try {
				AppPartner partner = client.get().uri("/internal/app-partner/{id}", id).exchange((req, res) -> {
					if (res.getStatusCode().value() == 404) {
						return null;
					}
					if (!res.getStatusCode().is2xxSuccessful()) {
						throw new UpstreamUnavailableException("partner-service answered " + res.getStatusCode().value(), null);
					}
					return res.bodyTo(AppPartner.class);
				});
				return Optional.ofNullable(partner).filter(p -> p.partnerId() != null);
			}
			catch (RestClientException e) {
				throw new UpstreamUnavailableException("cannot reach partner-service", e);
			}
		});
	}

	public void clearCache() {
		cache.clear();
		appCache.clear();
	}

}
