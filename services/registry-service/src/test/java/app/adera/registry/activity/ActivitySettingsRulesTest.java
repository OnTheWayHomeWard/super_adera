package app.adera.registry.activity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** The field rules of PUT activity-settings, without a database. */
class ActivitySettingsRulesTest {

	private static Map<String, String> urlErrors(Object url) {
		Map<String, String> errors = new LinkedHashMap<>();
		ActivitySettingsService.url(url, "feedUrl", errors);
		return errors;
	}

	@Test
	void httpsUrlsAreAcceptedAndHttpOnlyForThisMachine() {
		assertThat(urlErrors("https://rides.example.et/adera/activities")).isEmpty();
		assertThat(urlErrors("http://localhost:8080/feed")).isEmpty();
		assertThat(urlErrors("http://127.0.0.1:5000/feed")).isEmpty();
		assertThat(urlErrors(null)).isEmpty();
	}

	@Test
	void otherUrlsAreRefused() {
		assertThat(urlErrors("http://rides.example.et/feed")).containsKey("feedUrl");
		// a host that only starts with "localhost" is not this machine
		assertThat(urlErrors("http://localhost.evil.example/feed")).containsKey("feedUrl");
		assertThat(urlErrors("https://user:pw@rides.example.et/feed")).containsKey("feedUrl");
		assertThat(urlErrors("ftp://rides.example.et/feed")).containsKey("feedUrl");
		assertThat(urlErrors("not a url")).containsKey("feedUrl");
		assertThat(urlErrors("")).containsKey("feedUrl");
		assertThat(urlErrors(42)).containsKey("feedUrl");
		assertThat(urlErrors("https://rides.example.et/" + "a".repeat(500))).containsEntry("feedUrl", "max 500 characters");
	}

	@Test
	void typesAreCheckedDeduplicatedAndKeptInCatalogOrder() {
		Map<String, String> errors = new LinkedHashMap<>();
		assertThat(ActivitySettingsService.types(List.of("RATING", "yes_no", "rating"), errors)).containsExactly("yes_no", "rating");
		assertThat(errors).isEmpty();
		assertThat(ActivitySettingsService.types(null, errors)).isEmpty();
		ActivitySettingsService.types(List.of("yes_no", "poll"), errors);
		assertThat(errors.get("allowedTypes")).contains("unknown type 'poll'");
		errors.clear();
		ActivitySettingsService.types("yes_no", errors);
		assertThat(errors).containsKey("allowedTypes");
	}

	@Test
	void allEightCardTypesExist() {
		assertThat(ActivitySettingsService.TYPES).containsExactlyInAnyOrderElementsOf(
				Arrays.asList("info", "yes_no", "choice", "dropdown", "multi_choice", "rating", "text", "status"));
	}

}
