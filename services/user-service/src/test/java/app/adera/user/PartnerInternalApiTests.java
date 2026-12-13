package app.adera.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.user.admin.AuditClient;
import app.adera.user.auth.KratosClient;
import app.adera.user.registry.RegistryAppClient;
import app.adera.user.registry.RegistryAppClient.AppInfo;
import app.adera.user.registry.RegistryAppClient.GrantedPermission;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** /internal/partner/apps/{id}/**: what the partner portal may know about an app's users. Counts and the app's own ids, never a person. */
@SpringBootTest(properties = { "adera.user.storage.type=memory", "adera.user.alias-hmac-secret=alias-test-secret", "adera.user.gateway-secret=gw-secret",
		"adera.user.internal-secret=int-secret" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PartnerInternalApiTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	KratosClient kratos;

	@MockitoBean
	AuditClient audit;

	@MockitoBean
	RegistryAppClient registry;

	private final UUID appId = UUID.randomUUID();

	@BeforeEach
	void registryKnowsTheApp() {
		AppInfo info = new AppInfo(appId, "pi-" + appId.toString().substring(0, 6), Map.of("en", "P"), "LIVE", List.of(
				new GrantedPermission("user.basic", "Your Adera id", Map.of(), "x"),
				new GrantedPermission("location.fine", "Your precise location", Map.of("en", "Find a driver near you."), "x")));
		when(registry.app(any())).thenAnswer(inv -> inv.getArgument(0).equals(appId.toString()) ? Optional.of(info) : Optional.empty());
	}

	private UUID user(String email, String phone) {
		UUID id = UUID.randomUUID();
		jdbc.sql("INSERT INTO app_user (id, email, phone_e164, first_name, status, created_at, updated_at) VALUES (:id, :e, :p, 'Abebe', 'ACTIVE', now(), now())")
			.param("id", id).param("e", email).param("p", phone).update();
		return id;
	}

	private void alias(UUID user, String alias, String createdAgo, String openedAgo) {
		jdbc.sql("INSERT INTO app_user_alias (app_id, alias, user_id, created_at, last_opened_at) VALUES (:a, :al, :u, now() - CAST(:c AS interval), now() - CAST(:o AS interval))")
			.param("a", appId).param("al", alias).param("u", user).param("c", createdAgo).param("o", openedAgo).update();
	}

	private void consent(UUID user, String capability, String state) {
		jdbc.sql("INSERT INTO app_consent (user_id, app_id, capability, state, denial_count, decided_at, source) VALUES (:u, :a, :c, :s, 0, now(), 'DIALOG')")
			.param("u", user).param("a", appId).param("c", capability).param("s", state).update();
	}

	@Test
	void statsAndUsersWithoutPersonalData() throws Exception {
		String tag = UUID.randomUUID().toString().substring(0, 6);
		UUID a = user("a" + tag + "@example.com", "+2519" + tag.hashCode() % 1000), b = user(null, null), c = user(null, null), gone = user(null, null);
		alias(a, "u_p_a" + tag, "40 days", "1 day");
		alias(b, "u_p_b" + tag, "10 days", "10 days");
		alias(c, "u_p_c" + tag, "2 days", "2 days");
		alias(gone, "u_p_g" + tag, "1 day", "1 day");
		jdbc.sql("UPDATE app_user SET deleted_at = now(), status = 'DELETED' WHERE id = :u").param("u", gone).update();
		consent(a, "location.fine", "GRANTED");
		consent(b, "location.fine", "BLOCKED");
		consent(c, "user.basic", "DENIED");

		mvc.perform(get("/internal/partner/apps/{id}/users/stats", appId).header("X-Internal-Secret", "int-secret")).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.active7d").value(2)).andExpect(jsonPath("$.active30d").value(3))
			.andExpect(jsonPath("$.newLast30d").value(2))
			.andExpect(jsonPath("$.byCapability[?(@.key=='location.fine')].granted").value(1))
			.andExpect(jsonPath("$.byCapability[?(@.key=='location.fine')].denied").value(1))
			.andExpect(jsonPath("$.byCapability[?(@.key=='location.fine')].notAsked").value(1))
			.andExpect(jsonPath("$.byCapability[?(@.key=='user.basic')].granted").value(2))
			.andExpect(jsonPath("$.byCapability[?(@.key=='user.basic')].denied").value(1));

		String page1 = mvc.perform(get("/internal/partner/apps/{id}/users?limit=2", appId).header("X-Internal-Secret", "int-secret")).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].alias").value("u_p_c" + tag))
			.andExpect(jsonPath("$[0].consents['user.basic']").value("DENIED")).andExpect(jsonPath("$[0].consents['location.fine']").value("NOT_ASKED"))
			.andExpect(jsonPath("$[1].consents['location.fine']").value("DENIED"))
			.andReturn().getResponse().getContentAsString();
		String at = JsonPath.read(page1, "$[1].firstOpenedAt");
		String last = JsonPath.read(page1, "$[1].alias");
		String page2 = mvc.perform(get("/internal/partner/apps/{id}/users?limit=2&beforeAt={at}&beforeId={al}", appId, at, last).header("X-Internal-Secret", "int-secret"))
			.andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].alias").value("u_p_a" + tag))
			.andExpect(jsonPath("$[0].consents['location.fine']").value("GRANTED")).andReturn().getResponse().getContentAsString();
		for (String body : List.of(page1, page2)) {
			assertThat(body).doesNotContain("example.com").doesNotContain("Abebe").doesNotContain(a.toString()).doesNotContain("userId")
				.doesNotContain("u_p_g" + tag);
		}
	}

	@Test
	void activityReportsWithoutTheReporter() throws Exception {
		UUID reporter = user(null, null);
		jdbc.sql("INSERT INTO activity_report (id, app_id, user_id, card_id, reason, note, card, created_at) VALUES (:id, :a, :u, 'card-1', 'SPAM', 'meh', '{}'::jsonb, now())")
			.param("id", UUID.randomUUID()).param("a", appId).param("u", reporter).update();
		String body = mvc.perform(get("/internal/partner/apps/{id}/activity-reports", appId).header("X-Internal-Secret", "int-secret")).andExpect(status().isOk())
			.andExpect(jsonPath("$[0].kind").value("ACTIVITY_CARD")).andExpect(jsonPath("$[0].reason").value("SPAM")).andExpect(jsonPath("$[0].cardId").value("card-1"))
			.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain(reporter.toString()).doesNotContain("userId");
	}

	@Test
	void onlyOtherServicesAndKnownApps() throws Exception {
		mvc.perform(get("/internal/partner/apps/{id}/users/stats", appId)).andExpect(status().isUnauthorized());
		mvc.perform(get("/internal/partner/apps/{id}/users", appId).header("X-Gateway-Secret", "gw-secret")).andExpect(status().isUnauthorized());
		mvc.perform(get("/internal/partner/apps/{id}/users/stats", UUID.randomUUID()).header("X-Internal-Secret", "int-secret")).andExpect(status().isNotFound());
	}

}
