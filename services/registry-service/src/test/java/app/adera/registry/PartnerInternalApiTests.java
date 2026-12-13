package app.adera.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.registry.auth.KratosClient;
import app.adera.registry.auth.Role;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/** /internal/partner/**: the partner portal's read models and change requests (checked and applied with the staff rules). */
@SpringBootTest(properties = { "adera.registry.storage.type=memory", "adera.registry.internal-secret=int-secret", "adera.registry.gateway-secret=gw-secret" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PartnerInternalApiTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper mapper;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	KratosClient kratos;

	private final UUID staffId = UUID.randomUUID();

	private UUID createApp() throws Exception {
		String slug = "pi-" + UUID.randomUUID().toString().substring(0, 8);
		String res = mvc.perform(post("/admin/api/v1/apps").header("X-Gateway-Secret", "gw-secret").header("X-Staff-Id", staffId.toString())
				.header("X-Staff-Role", Role.ADMIN.name()).contentType(MediaType.APPLICATION_JSON)
				.content(mapper.writeValueAsString(Map.of("slug", slug, "name", Map.of("en", "App " + slug)))))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return UUID.fromString(JsonPath.read(res, "$.id"));
	}

	private ResultActions change(UUID appId, Map<String, Object> body) throws Exception {
		return mvc.perform(post("/internal/partner/apps/{id}/changes", appId).header("X-Internal-Secret", "int-secret")
			.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
	}

	private Map<String, Object> actor(Role role) {
		return Map.of("id", staffId.toString(), "role", role.name(), "ip", "198.51.100.7");
	}

	@Test
	void onlyOtherServices() throws Exception {
		UUID app = createApp();
		mvc.perform(get("/internal/partner/apps/{id}", app)).andExpect(status().isUnauthorized());
		mvc.perform(get("/internal/partner/apps/{id}", app).header("X-Gateway-Secret", "gw-secret")).andExpect(status().isUnauthorized());
	}

	@Test
	void dryRunUsesTheStaffRulesAndKeepsNothing() throws Exception {
		UUID app = createApp();
		change(app, Map.of("type", "CAPABILITY_GRANT", "payload", Map.of("capability", "user.full_name")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("validation_failed")).andExpect(jsonPath("$.fields.purpose").exists());
		change(app, Map.of("type", "CAPABILITY_GRANT", "payload", Map.of("capability", "nope.x")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.capability").exists());
		change(app, Map.of("type", "APP_IPS", "payload", Map.of("allowedIps", List.of("not-an-ip"))))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.allowedCidrs").exists());
		change(app, Map.of("type", "PAYMENT_SETTINGS", "payload", Map.of("allowHold", true)))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.allowHold").value("unknown field"));
		change(app, Map.of("type", "STATUS", "payload", Map.of("target", "LIVE")))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("not_ready_for_live"));
		change(app, Map.of("type", "STATUS", "payload", Map.of("target", "KILLED")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.target").exists());
		change(app, Map.of("type", "WHATEVER", "payload", Map.of())).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.type").exists());
		change(UUID.randomUUID(), Map.of("type", "STATUS", "payload", Map.of("target", "PAUSED"))).andExpect(status().isNotFound());

		long audits = jdbc.sql("SELECT count(*) FROM audit_event WHERE target_id = :t").param("t", app.toString()).query(Long.class).single();
		change(app, Map.of("type", "CAPABILITY_GRANT", "payload", Map.of("capability", "user.full_name", "purpose", Map.of("en", "Greet you by your name.")),
				"dryRun", true)).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(true));
		long grants = jdbc.sql("SELECT count(*) FROM app_capability WHERE app_id = :a").param("a", app).query(Long.class).single();
		assertThat(grants).isZero();
		assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE target_id = :t").param("t", app.toString()).query(Long.class).single()).isEqualTo(audits);
	}

	@Test
	void applyMakesTheChangeAsTheStaffMember() throws Exception {
		UUID app = createApp();
		Map<String, Object> grant = Map.of("type", "CAPABILITY_GRANT", "payload", Map.of("capability", "notify.sms"), "dryRun", false);
		change(app, grant).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.actor").exists());
		change(app, Map.of("type", "CAPABILITY_GRANT", "payload", Map.of("capability", "notify.sms"), "dryRun", false, "actor", actor(Role.VIEWER)))
			.andExpect(status().isForbidden());
		change(app, Map.of("type", "CAPABILITY_GRANT", "payload", Map.of("capability", "notify.sms"), "dryRun", false, "actor", actor(Role.ADMIN)))
			.andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(true));
		change(app, Map.of("type", "NOTIFICATION_LIMITS", "payload", Map.of("channel", "SMS", "maxPerDay", 50), "dryRun", false, "actor", actor(Role.ADMIN)))
			.andExpect(status().isOk());
		change(app, Map.of("type", "APP_URLS", "payload", Map.of("entryUrl", "https://p.example.com/app", "callbackUrl", "https://p.example.com/cb"),
				"dryRun", false, "actor", actor(Role.ADMIN))).andExpect(status().isOk());
		change(app, Map.of("type", "APP_IPS", "payload", Map.of("allowedIps", List.of("203.0.113.10")), "dryRun", false, "actor", actor(Role.ADMIN)))
			.andExpect(status().isOk());
		change(app, Map.of("type", "LISTING", "payload", Map.of("category", "travel", "description", Map.of("en", "Rides")), "dryRun", false, "actor",
				actor(Role.ADMIN))).andExpect(status().isOk());
		change(app, Map.of("type", "ACTIVITY_SETTINGS", "payload", Map.of("enabled", true), "dryRun", false, "actor", actor(Role.ADMIN))).andExpect(status().isOk());
		change(app, Map.of("type", "PAYMENT_SETTINGS", "payload", Map.of("allowedCurrencies", List.of("USD"), "minAmountMinor", 100), "dryRun", false, "actor",
				actor(Role.ADMIN))).andExpect(status().isOk());

		mvc.perform(get("/internal/partner/apps/{id}", app).header("X-Internal-Secret", "int-secret")).andExpect(status().isOk())
			.andExpect(jsonPath("$.detail.capabilities[?(@.capability=='notify.sms')].state").value("GRANTED"))
			.andExpect(jsonPath("$.detail.notificationLimits[?(@.channel=='SMS')].maxPerDay").value(50))
			.andExpect(jsonPath("$.detail.app.entryUrl").value("https://p.example.com/app"))
			.andExpect(jsonPath("$.detail.app.categories[0]").value("travel"))
			.andExpect(jsonPath("$.detail.environments[?(@.environment=='DEV')].callbackUrl").value("https://p.example.com/cb"))
			.andExpect(jsonPath("$.detail.environments[?(@.environment=='DEV')].allowedCidrs[0]").value("203.0.113.10/32"))
			.andExpect(jsonPath("$.detail.payment.allowedCurrencies[0]").value("USD"))
			.andExpect(jsonPath("$.detail.activitySettings.enabled").value(true))
			.andExpect(jsonPath("$.catalog[?(@.key=='user.full_name')].sensitive").value(true));
		long byStaff = jdbc.sql("SELECT count(*) FROM audit_event WHERE target_id = :t AND actor_id = :s AND action = 'capability.set'")
			.param("t", app.toString()).param("s", staffId).query(Long.class).single();
		assertThat(byStaff).isEqualTo(1);
	}

	@Test
	void paymentSettingsForPaymentService() throws Exception {
		UUID app = createApp();
		mvc.perform(get("/internal/apps/{id}/payment-settings", app)).andExpect(status().isUnauthorized());
		mvc.perform(get("/internal/apps/{id}/payment-settings", app).header("X-Internal-Secret", "int-secret")).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DRAFT")).andExpect(jsonPath("$.allowedCurrencies.length()").value(0))
			.andExpect(jsonPath("$.minAmountMinor").isEmpty()).andExpect(jsonPath("$.allowHold").value(false));
		change(app, Map.of("type", "PAYMENT_SETTINGS", "payload", Map.of("allowedCurrencies", List.of("USD", "ETB"), "minAmountMinor", 100, "maxAmountMinor", 500000),
				"dryRun", false, "actor", actor(Role.ADMIN))).andExpect(status().isOk());
		mvc.perform(get("/internal/apps/{id}/payment-settings", app).header("X-Internal-Secret", "int-secret"))
			.andExpect(jsonPath("$.allowedCurrencies[1]").value("ETB")).andExpect(jsonPath("$.maxAmountMinor").value(500000))
			.andExpect(jsonPath("$.name.en").exists()).andExpect(jsonPath("$.slug").exists());
		mvc.perform(get("/internal/apps/{id}/payment-settings", UUID.randomUUID()).header("X-Internal-Secret", "int-secret")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error").value("not_found"));
	}

	@Test
	void reviewsAndReportsNeverNameTheUser() throws Exception {
		UUID app = createApp();
		UUID user = UUID.randomUUID();
		Instant t = Instant.parse("2026-10-01T10:00:00Z");
		for (int i = 0; i < 3; i++) {
			jdbc.sql("INSERT INTO app_review (id, app_id, user_id, rating, comment, status, created_at, updated_at) VALUES (:id, :a, :u, :r, :c, 'VISIBLE', :t, :t)")
				.param("id", UUID.randomUUID()).param("a", app).param("u", UUID.randomUUID()).param("r", 3 + (i % 3)).param("c", "review " + i)
				.param("t", Timestamp.from(t.plusSeconds(i))).update();
		}
		jdbc.sql("INSERT INTO app_report (id, app_id, user_id, reason, details, status, created_at) VALUES (:id, :a, :u, 'SPAM', 'too many ads', 'OPEN', :t)")
			.param("id", UUID.randomUUID()).param("a", app).param("u", user).param("t", Timestamp.from(t)).update();

		String page1 = mvc.perform(get("/internal/partner/apps/{id}/reviews?limit=2", app).header("X-Internal-Secret", "int-secret"))
			.andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.items[0].text").value("review 2"))
			.andExpect(jsonPath("$.items[0].userId").doesNotExist()).andReturn().getResponse().getContentAsString();
		String lastAt = JsonPath.read(page1, "$.items[1].createdAt");
		String lastId = JsonPath.read(page1, "$.items[1].id");
		mvc.perform(get("/internal/partner/apps/{id}/reviews?limit=2&beforeAt={at}&beforeId={id}", app, lastAt, lastId).header("X-Internal-Secret", "int-secret"))
			.andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].text").value("review 0"));
		String reports = mvc.perform(get("/internal/partner/apps/{id}/reports", app).header("X-Internal-Secret", "int-secret"))
			.andExpect(status().isOk()).andExpect(jsonPath("$[0].kind").value("APP")).andExpect(jsonPath("$[0].note").value("too many ads"))
			.andReturn().getResponse().getContentAsString();
		assertThat(reports).doesNotContain(user.toString()).doesNotContain("userId");
		mvc.perform(get("/internal/partner/apps?ids={a},{b}", app, UUID.randomUUID()).header("X-Internal-Secret", "int-secret"))
			.andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].appId").value(app.toString()));
	}

}
