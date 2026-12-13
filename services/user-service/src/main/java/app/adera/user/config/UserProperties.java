package app.adera.user.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "adera.user")
public record UserProperties(
		@DefaultValue("") String gatewaySecret,
		@DefaultValue("") String internalSecret,
		@DefaultValue("") String aliasHmacSecret,
		@DefaultValue Kratos kratos,
		@DefaultValue Registry registry,
		@DefaultValue Notification notification,
		@DefaultValue Storage storage,
		@DefaultValue Avatar avatar,
		@DefaultValue Activity activity,
		@DefaultValue("16384") int extraMaxBytes) {

	public record Kratos(
			@DefaultValue("http://localhost:4433") String publicUrl,
			@DefaultValue("http://localhost:4434") String adminUrl) {
	}

	/** Where the central audit log lives (registry-service, internal network). */
	public record Registry(
			@DefaultValue("http://localhost:8087") String url) {
	}

	/** notification-service holds the Adera signing key; it signs the launch tokens (internal call). */
	public record Notification(
			@DefaultValue("http://localhost:8085") String url) {
	}

	public record Storage(
			@DefaultValue("http://localhost:9000") String endpoint,
			@DefaultValue("http://localhost:9000") String publicEndpoint,
			@DefaultValue("adera-media") String bucket,
			@DefaultValue("") String accessKey,
			@DefaultValue("") String secretKey,
			@DefaultValue("us-east-1") String region,
			@DefaultValue("60") int presignMinutes) {
	}

	/**
	 * Activities (docs section 17). {@code sourceInactiveDays}: an app the user has not opened for this long stops being an activity
	 * source. {@code maxSources}: at most this many sources per user (most recently opened first). {@code settingsCacheSeconds}: how long
	 * registry-service's activity settings are reused, so a kill switch bites within this time.
	 */
	public record Activity(
			@DefaultValue("90") int sourceInactiveDays,
			@DefaultValue("20") int maxSources,
			@DefaultValue("15") int settingsCacheSeconds) {
	}

	public record Avatar(
			@DefaultValue("5242880") int maxBytes,
			@DefaultValue("512") int sizePx) {
	}

}
