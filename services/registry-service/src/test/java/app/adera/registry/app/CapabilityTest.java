package app.adera.registry.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class CapabilityTest {

	@Test
	void activityPostIsAnAskableCapabilityInItsOwnGroup() {
		Capability c = Capability.byKey("activity.post").orElseThrow();
		assertThat(c.group()).isEqualTo("Activities");
		assertThat(c.label()).isEqualTo("Post to your Activity");
		assertThat(c.defaultPurpose()).isEqualTo("Show you questions and updates in Activity.");
		// staff may grant it without writing a purpose sentence; nothing is sent, so there is no notification limit to create
		assertThat(c.purposeRequired()).isFalse();
		assertThat(c.limitChannel()).isNull();
	}

	@Test
	void everyCapabilityHasAGroupAndAUniqueKey() {
		assertThat(Arrays.stream(Capability.values()).map(Capability::group)).allMatch(g -> g != null && !g.isBlank());
		assertThat(Arrays.stream(Capability.values()).map(Capability::key).distinct().count()).isEqualTo(Capability.values().length);
	}

}
