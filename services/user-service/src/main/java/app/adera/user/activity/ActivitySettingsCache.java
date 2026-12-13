package app.adera.user.activity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import app.adera.user.config.UserProperties;
import app.adera.user.registry.RegistryAppClient;
import org.springframework.stereotype.Component;

/**
 * registry-service's activity settings (every configured app and the global kill switch), reused for a few seconds
 * ({@code adera.user.activity.settings-cache-seconds}, default 15). Every phone that opens the Activity tab needs them, so without this
 * each refresh would cost a registry call; with it, a kill switch still bites within those seconds. When registry cannot answer the
 * caller gets 503 (never older settings than the cache time: a kill must not be hidden by a stale copy).
 */
@Component
public class ActivitySettingsCache {

	private record Entry(RegistryAppClient.ActivitySettings settings, Instant until) {
	}

	private final RegistryAppClient registry;
	private final Clock clock;
	private final Duration ttl;
	private volatile Entry entry;

	public ActivitySettingsCache(RegistryAppClient registry, Clock clock, UserProperties props) {
		this.registry = registry;
		this.clock = clock;
		this.ttl = Duration.ofSeconds(Math.max(0, props.activity().settingsCacheSeconds()));
	}

	public RegistryAppClient.ActivitySettings get() {
		Entry e = entry;
		if (e != null && e.until().isAfter(clock.instant())) {
			return e.settings();
		}
		synchronized (this) {
			e = entry;
			if (e != null && e.until().isAfter(clock.instant())) {
				return e.settings();
			}
			RegistryAppClient.ActivitySettings fresh = registry.activitySettings();
			entry = new Entry(fresh, clock.instant().plus(ttl));
			return fresh;
		}
	}

}
