package app.adera.user.activity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.user.registry.RegistryAppClient.ActivityApp;
import org.junit.jupiter.api.Test;

class ActivitySourceServiceTest {

	@Test
	void ifNoneMatchAcceptsListsWeakTagsAndStar() {
		String tag = "\"src-abc\"";
		assertThat(ActivitySourceService.matches(null, tag)).isFalse();
		assertThat(ActivitySourceService.matches("", tag)).isFalse();
		assertThat(ActivitySourceService.matches("\"src-abc\"", tag)).isTrue();
		assertThat(ActivitySourceService.matches("W/\"src-abc\"", tag)).isTrue();
		assertThat(ActivitySourceService.matches("\"x\", \"src-abc\"", tag)).isTrue();
		assertThat(ActivitySourceService.matches("*", tag)).isTrue();
		assertThat(ActivitySourceService.matches("\"src-abd\"", tag)).isFalse();
		assertThat(ActivitySourceService.matches("src-abc", tag)).isFalse();
	}

	private static ActivityApp app(boolean enabled, boolean killed, String status, boolean granted, String feed, String answer) {
		return new ActivityApp(UUID.randomUUID(), "s", Map.of("en", "S"), null, null, status, enabled, killed, List.of("info"), 3, 24, 120, 4096, feed,
				answer, granted);
	}

	@Test
	void anAppIsASourceOnlyWhenEveryAppSideConditionHolds() {
		assertThat(ActivitySourceService.isSource(app(true, false, "LIVE", true, "https://f", "https://a"))).isTrue();
		assertThat(ActivitySourceService.isSource(app(false, false, "LIVE", true, "https://f", "https://a"))).isFalse();
		assertThat(ActivitySourceService.isSource(app(true, true, "LIVE", true, "https://f", "https://a"))).isFalse();
		assertThat(ActivitySourceService.isSource(app(true, false, "PAUSED", true, "https://f", "https://a"))).isFalse();
		assertThat(ActivitySourceService.isSource(app(true, false, "LIVE", false, "https://f", "https://a"))).isFalse();
		assertThat(ActivitySourceService.isSource(app(true, false, "LIVE", true, null, "https://a"))).isFalse();
		assertThat(ActivitySourceService.isSource(app(true, false, "LIVE", true, "https://f", null))).isFalse();
	}

}
