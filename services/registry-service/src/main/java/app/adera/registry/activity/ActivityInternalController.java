package app.adera.registry.activity;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import app.adera.registry.app.AppService;
import app.adera.registry.app.MiniApp;
import app.adera.registry.app.MiniAppRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /internal/activity-settings}: everything user-service needs to decide which apps a user may get activity cards from, in
 * one call that it caches for about 15 seconds (so a kill switch bites within that time without a call per user). Only apps with a
 * settings row are listed. Protected by the internal secret (TrustFilter), never routed by the gateway.
 */
@RestController
public class ActivityInternalController {

	/**
	 * One configured app. {@code logoUrl} is a signed link that changes on every call, so {@code logoImageId} (stable) is given too:
	 * user-service hashes the id, not the link, for its ETag.
	 */
	public record InternalApp(UUID appId, String slug, Map<String, String> name, String logoUrl, UUID logoImageId, String status, boolean enabled,
			boolean killed, List<String> allowedTypes, int maxCards, int maxHours, int minRefreshSeconds, int maxCardBytes, String feedUrl,
			String answerUrl, boolean activityPostGranted) {
	}

	public record InternalSettings(boolean killAll, List<InternalApp> apps) {
	}

	private final ActivitySettingsRepository settings;
	private final MiniAppRepository apps;
	private final AppService appService;

	public ActivityInternalController(ActivitySettingsRepository settings, MiniAppRepository apps, AppService appService) {
		this.settings = settings;
		this.apps = apps;
		this.appService = appService;
	}

	@GetMapping("/internal/activity-settings")
	@Transactional(readOnly = true)
	public InternalSettings all() {
		List<ActivitySettingsRepository.Settings> rows = settings.all();
		Map<UUID, MiniApp> byId = apps.findAllById(rows.stream().map(ActivitySettingsRepository.Settings::appId).toList()).stream()
			.collect(Collectors.toMap(MiniApp::getId, Function.identity()));
		Set<UUID> granted = settings.activityPostGranted();
		List<InternalApp> out = rows.stream().filter(s -> byId.containsKey(s.appId())).map(s -> {
			MiniApp app = byId.get(s.appId());
			return new InternalApp(s.appId(), app.getSlug(), app.getName(), appService.logoUrl(app), app.getLogoImageId(), app.getStatus().name(),
					s.enabled(), s.killed(), s.allowedTypes(), s.maxCards(), s.maxHours(), s.minRefreshSeconds(), s.maxCardBytes(), s.feedUrl(),
					s.answerUrl(), granted.contains(s.appId()));
		}).toList();
		return new InternalSettings(settings.global().killAll(), out);
	}

}
