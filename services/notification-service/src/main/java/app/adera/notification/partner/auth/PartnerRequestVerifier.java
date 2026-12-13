package app.adera.notification.partner.auth;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import app.adera.notification.partner.PartnerProperties;
import app.adera.notification.partner.UpstreamUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The ADERA-SIG-1 checks for one partner request, in one place: {@link PartnerAuthFilter} runs them for our own {@code /v1/**}
 * and {@code POST /internal/partner-signatures/verify} runs exactly the same ones for other services (payment-service), so
 * there is a single implementation of what a valid partner request is. A request is accepted only if
 * <ol>
 * <li>it carries a timestamp within the allowed clock skew,</li>
 * <li>its signature verifies against the partner's registered PUBLIC key, over the method, path, timestamp and a hash of the whole body,</li>
 * <li>the key is active and belongs to the environment this deployment runs (otherwise 403 wrong_environment) and to an app that may run in it,</li>
 * <li>and it comes from one of that app's registered server addresses.</li>
 * </ol>
 */
@Component
public class PartnerRequestVerifier {

	private static final Logger log = LoggerFactory.getLogger(PartnerRequestVerifier.class);

	/** {@code context} is set when the request is accepted; otherwise {@code status} and {@code error} say why not. */
	public record Verdict(int status, String error, PartnerContext context) {

		static Verdict reject(int status, String error) {
			return new Verdict(status, error, null);
		}

		public boolean accepted() {
			return context != null;
		}

	}

	private final RegistryClient registry;
	private final PartnerProperties props;

	public PartnerRequestVerifier(RegistryClient registry, PartnerProperties props) {
		this.registry = registry;
		this.props = props;
	}

	/**
	 * @param pathAndQuery the path as received, with {@code ?query} when there is one
	 * @param bodySha256B64 base64 SHA-256 of the exact body bytes (of nothing for an empty body)
	 * @param clientIp the caller's address (from the gateway's X-Client-IP only when the gateway secret proved it)
	 */
	public Verdict verify(String keyId, String timestamp, String signature, String method, String pathAndQuery, String bodySha256B64, String clientIp) {
		if (blank(keyId) || blank(timestamp) || blank(signature)) {
			return Verdict.reject(401, "missing_signature");
		}
		long ts;
		try {
			ts = Long.parseLong(timestamp.trim());
		}
		catch (NumberFormatException e) {
			return Verdict.reject(401, "invalid_timestamp");
		}
		if (Math.abs(Instant.now().getEpochSecond() - ts) > props.maxSkewMinutes() * 60L) {
			return Verdict.reject(401, "stale_timestamp");
		}
		try {
			Optional<RegistryClient.ParsedKey> key = registry.key(keyId.trim());
			if (key.isEmpty()) {
				return Verdict.reject(401, "unknown_key");
			}
			if (!key.get().info().usable()) {
				return Verdict.reject(401, "key_revoked_or_expired");
			}
			String canonical = Signatures.canonicalRequestWithHash(timestamp.trim(), method, pathAndQuery, bodySha256B64);
			if (!Signatures.verify(key.get().publicKey(), canonical, signature)) {
				return Verdict.reject(401, "invalid_signature");
			}
			RegistryClient.KeyInfo info = key.get().info();
			// one environment per deployment: a key of the other environment is valid somewhere else, not here
			if (!registry.deployment().equals(info.environment())) {
				return Verdict.reject(403, "wrong_environment");
			}
			if (info.deploymentEnvironment() != null && !registry.deployment().equals(info.deploymentEnvironment())) {
				log.error("partner auth: registry-service runs as {} but this service as {} (ADERA_ENV differs between the two)",
						info.deploymentEnvironment(), registry.deployment());
				return Verdict.reject(503, "service_unavailable");
			}
			Optional<RegistryClient.AppContext> app = registry.context(info.appId());
			if (app.isEmpty()) {
				return Verdict.reject(401, "unknown_app");
			}
			if (!app.get().usable()) {
				return Verdict.reject(403, app.get().denyReason() == null ? "app_not_active" : app.get().denyReason());
			}
			if (!Cidrs.matchesAny(app.get().allowedCidrs(), clientIp)) {
				return Verdict.reject(403, "ip_not_allowed");
			}
			return new Verdict(200, null, new PartnerContext(info.appId(), registry.deployment(), info.keyId(), app.get().slug(),
					Set.copyOf(app.get().grantedCapabilities()), app.get().notificationLimits(), signature.trim()));
		}
		catch (UpstreamUnavailableException e) {
			log.error("partner auth: {}", e.getMessage());
			return Verdict.reject(503, "service_unavailable");
		}
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}

}
