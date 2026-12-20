package app.adera.notification.partner.delivery;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.notification.partner.PartnerProperties;
import app.adera.notification.partner.TtlCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The face of the app a notification comes from: its approved name and logo (from registry-service), put on every push
 * and inbox item so the phone can show the mini app instead of Adera. Partners never choose this picture: it is always
 * the logo staff approved for the app, so an app cannot dress up as a bank.
 * <p>
 * Best effort: if the registry cannot be reached the notification still goes out, only without the app's face. Cached for
 * 5 minutes (a new logo has a new link, so a cached old one is merely late, never broken).
 */
@Component
public class AppBrandClient {

	/** {@code name}: English (else the first) name; {@code names}: every language; {@code logoUrl}: stable https link, or null. */
	public record Brand(UUID appId, String slug, String name, Map<String, String> names, String logoUrl, String brandColor) {
	}

	record RegistryBrand(UUID appId, String slug, Map<String, String> name, UUID logoImageId, String brandColor) {
	}

	private static final Logger log = LoggerFactory.getLogger(AppBrandClient.class);

	private final RestClient client;
	private final String publicApiUrl;
	private final TtlCache<UUID, Brand> cache = new TtlCache<>(Duration.ofMinutes(5));

	public AppBrandClient(PartnerProperties props, RestClient.Builder builder, @Value("${adera.push.public-api-url:}") String publicApiUrl) {
		this.client = builder.baseUrl(props.registryUrl()).defaultHeader("X-Internal-Secret", props.internalSecret()).build();
		this.publicApiUrl = publicApiUrl == null ? "" : publicApiUrl.trim().replaceAll("/+$", "");
	}

	public Optional<Brand> brand(UUID appId) {
		if (appId == null) {
			return Optional.empty();
		}
		try {
			return cache.get(appId, this::load);
		}
		catch (RuntimeException e) {
			log.warn("app brand for {} not available ({}); sending without it", appId, e.getMessage());
			return Optional.empty();
		}
	}

	private Optional<Brand> load(UUID appId) {
		RegistryBrand b = client.get().uri("/internal/apps/{id}/brand", appId).exchange((req, res) -> {
			if (res.getStatusCode().value() == 404) {
				return null;
			}
			if (!res.getStatusCode().is2xxSuccessful()) {
				throw new IllegalStateException("registry answered " + res.getStatusCode().value());
			}
			return res.bodyTo(RegistryBrand.class);
		});
		if (b == null) {
			return Optional.empty();
		}
		Map<String, String> names = b.name() == null ? Map.of() : b.name();
		String name = names.getOrDefault("en", names.values().stream().findFirst().orElse(b.slug()));
		return Optional.of(new Brand(appId, b.slug(), name, names, logoUrl(appId, b.logoImageId()), b.brandColor()));
	}

	/** Only an https link is given out: iOS notification extensions refuse plain http. */
	String logoUrl(UUID appId, UUID imageId) {
		if (imageId == null || !publicApiUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
			return null;
		}
		return publicApiUrl + "/api/v1/app-logos/" + appId + "/" + imageId + ".png";
	}

}
