package app.adera.partner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param gatewaySecret shared secret the gateway adds to every request it forwards (staff and partners alike)
 * @param internalSecret shared secret for service-to-service calls (/internal/**), in both directions
 * @param requireAal2 partners must have finished the authenticator-app step (aal2) to use the portal API
 * @param environment the one environment this deployment is (dev | prod): which allowed IPs and callback URL the portal shows first
 * @param portalUrl where partners sign in (put in the invitation email)
 */
@ConfigurationProperties(prefix = "adera.partner")
public record PartnerProperties(
		@DefaultValue("") String gatewaySecret,
		@DefaultValue("") String internalSecret,
		@DefaultValue("true") boolean requireAal2,
		@DefaultValue("dev") String environment,
		@DefaultValue("http://127.0.0.1:9080/partners/") String portalUrl,
		@DefaultValue("http://localhost:8087") String registryUrl,
		@DefaultValue("http://localhost:8086") String userServiceUrl,
		@DefaultValue("http://localhost:8085") String notificationUrl,
		@DefaultValue Kratos kratos,
		@DefaultValue Storage storage,
		@DefaultValue("10485760") int documentMaxBytes) {

	public record Kratos(
			@DefaultValue("http://localhost:4433") String publicUrl,
			@DefaultValue("http://localhost:4434") String adminUrl) {
	}

	/** The PRIVATE bucket for KYC documents (never public; files only leave as short presigned links). */
	public record Storage(
			@DefaultValue("http://localhost:9000") String endpoint,
			@DefaultValue("http://localhost:9000") String publicEndpoint,
			@DefaultValue("adera-partner-documents") String bucket,
			@DefaultValue("") String accessKey,
			@DefaultValue("") String secretKey,
			@DefaultValue("us-east-1") String region,
			@DefaultValue("5") int presignMinutes) {
	}

}
