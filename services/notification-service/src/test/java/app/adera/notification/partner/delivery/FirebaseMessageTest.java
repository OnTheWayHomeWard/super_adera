package app.adera.notification.partner.delivery;

import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class FirebaseMessageTest {

	@Test
	void buildsInBothAndroidModesWithAndWithoutALogo() {
		Map<String, String> withLogo = Map.of("appId", UUID.randomUUID().toString(), "appName", "Bridge Lab",
				"appLogoUrl", "https://api.example.test/api/v1/app-logos/a/b.png");
		for (boolean dataOnly : new boolean[] { false, true }) {
			assertThatCode(() -> FirebaseFcmProvider.message("tok", "Hi", "There", withLogo, dataOnly)).doesNotThrowAnyException();
			assertThatCode(() -> FirebaseFcmProvider.message("tok", "Hi", "There", Map.of(), dataOnly)).doesNotThrowAnyException();
		}
	}

}
