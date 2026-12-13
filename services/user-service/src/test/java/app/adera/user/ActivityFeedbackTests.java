package app.adera.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import app.adera.user.activity.ActivityCleanup;
import app.adera.user.admin.ApiException;
import app.adera.user.admin.AuditClient;
import app.adera.user.auth.KratosClient;
import app.adera.user.registry.RegistryAppClient;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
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

/** Activity reports and dropped-card counts (docs section 17): the phone's side and the staff side. */
@SpringBootTest(properties = { "adera.user.storage.type=memory", "adera.user.alias-hmac-secret=alias-test-secret" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ActivityFeedbackTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ActivityCleanup cleanup;

	@MockitoBean
	KratosClient kratos;

	@MockitoBean
	RegistryAppClient registry;

	@MockitoBean
	AuditClient audit;

	UUID user;
	UUID app;

	@BeforeEach
	void setUp() {
		user = UUID.randomUUID();
		app = UUID.randomUUID();
		jdbc.sql("INSERT INTO app_user (id, status, created_at, updated_at) VALUES (:id, 'ACTIVE', now(), now())").param("id", user).update();
		jdbc.sql("INSERT INTO app_user_alias (app_id, alias, user_id, created_at) VALUES (:a, :al, :u, now())")
			.param("a", app).param("al", "u_p_" + UUID.randomUUID().toString().replace("-", "")).param("u", user).update();
	}

	private ResultActions report(String body) throws Exception {
		return mvc.perform(post("/api/v1/activity-reports").header("X-User-Id", user.toString()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private String reportBody(String reason) {
		return "{\"appId\":\"" + app + "\",\"cardId\":\"timket-2027\",\"reason\":\"" + reason + "\",\"note\":\"asks for money\","
				+ "\"card\":{\"id\":\"timket-2027\",\"type\":\"yes_no\",\"title\":\"Send 100 birr\"}}";
	}

	private ResultActions drops(String body) throws Exception {
		return mvc.perform(post("/api/v1/activity-drops").header("X-User-Id", user.toString()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions staff(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder r, String role) throws Exception {
		return mvc.perform(r.header("X-Staff-Id", UUID.randomUUID().toString()).header("X-Staff-Role", role).contentType(MediaType.APPLICATION_JSON));
	}

	@Test
	void aReportIsStoredWithTheCardAndStaffResolveItOnce() throws Exception {
		String res = report(reportBody("SCAM")).andExpect(status().isCreated()).andExpect(jsonPath("$.id").exists()).andReturn().getResponse().getContentAsString();
		String id = JsonPath.read(res, "$.id");
		staff(get("/admin/api/v1/activity-reports").param("status", "OPEN").param("appId", app.toString()), "VIEWER").andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(id))
			.andExpect(jsonPath("$.items[0].card.title").value("Send 100 birr")).andExpect(jsonPath("$.items[0].reason").value("SCAM"))
			.andExpect(jsonPath("$.items[0].userId").doesNotExist()).andExpect(jsonPath("$.nextCursor").doesNotExist());

		staff(post("/admin/api/v1/activity-reports/{id}/resolve", id).content("{\"status\":\"ACTIONED\"}"), "VIEWER").andExpect(status().isForbidden());
		staff(post("/admin/api/v1/activity-reports/{id}/resolve", id).content("{\"status\":\"OPEN\"}"), "ADMIN").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields.status").exists());
		staff(post("/admin/api/v1/activity-reports/{id}/resolve", id).content("{\"status\":\"ACTIONED\",\"note\":\"app killed\"}"), "ADMIN")
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIONED")).andExpect(jsonPath("$.resolutionNote").value("app killed"));
		verify(audit).record(any(), eq("ADMIN"), eq("activities.report_resolve"), eq("activity_report"), eq(id), any(), any());
		staff(post("/admin/api/v1/activity-reports/{id}/resolve", id).content("{\"status\":\"DISMISSED\"}"), "ADMIN").andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("already_resolved"));
		staff(get("/admin/api/v1/activity-reports").param("status", "OPEN").param("appId", app.toString()), "VIEWER").andExpect(jsonPath("$.items.length()").value(0));
		staff(post("/admin/api/v1/activity-reports/{id}/resolve", UUID.randomUUID()).content("{\"status\":\"DISMISSED\"}"), "ADMIN").andExpect(status().isNotFound());
	}

	@Test
	void whenTheAuditLogIsDownTheResolutionIsUndone() throws Exception {
		String id = JsonPath.read(report(reportBody("SPAM")).andReturn().getResponse().getContentAsString(), "$.id");
		doThrow(new ApiException(503, "audit_unavailable")).when(audit).record(any(), any(), any(), any(), any(), any(), any());
		staff(post("/admin/api/v1/activity-reports/{id}/resolve", id).content("{\"status\":\"DISMISSED\"}"), "ADMIN").andExpect(status().isServiceUnavailable());
		assertThat(jdbc.sql("SELECT status FROM activity_report WHERE id = :id").param("id", UUID.fromString(id)).query(String.class).single()).isEqualTo("OPEN");
	}

	@Test
	void badReportsAreRefusedPerField() throws Exception {
		report("{\"appId\":\"x\",\"cardId\":\"\",\"reason\":\"BORING\",\"card\":\"text\",\"extra\":1}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("validation_failed")).andExpect(jsonPath("$.fields.appId").exists())
			.andExpect(jsonPath("$.fields.cardId").exists()).andExpect(jsonPath("$.fields.reason").exists())
			.andExpect(jsonPath("$.fields.card").exists()).andExpect(jsonPath("$.fields.extra").value("unknown field"));
		report("{\"appId\":\"" + app + "\",\"cardId\":\"c1\",\"reason\":\"OTHER\",\"card\":{\"body\":\"" + "x".repeat(8200) + "\"}}")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.card").exists());
		report("{\"appId\":\"" + UUID.randomUUID() + "\",\"cardId\":\"c1\",\"reason\":\"OTHER\",\"card\":{}}")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.appId").value("not an app you have opened"));
	}

	@Test
	void atMostTwentyReportsPerUserPerDay() throws Exception {
		for (int i = 0; i < 20; i++) {
			report(reportBody("SPAM")).andExpect(status().isCreated());
		}
		report(reportBody("SPAM")).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.error").value("rate_limited"));
		// yesterday's reports no longer count
		jdbc.sql("UPDATE activity_report SET created_at = now() - interval '25 hours' WHERE user_id = :u").param("u", user).update();
		report(reportBody("SPAM")).andExpect(status().isCreated());
	}

	@Test
	void reportsOlderThan90DaysAreDeleted() throws Exception {
		String id = JsonPath.read(report(reportBody("SPAM")).andReturn().getResponse().getContentAsString(), "$.id");
		jdbc.sql("UPDATE activity_report SET created_at = now() - interval '91 days' WHERE id = :id").param("id", UUID.fromString(id)).update();
		assertThat(cleanup.runOnce()).isGreaterThanOrEqualTo(1);
		assertThat(jdbc.sql("SELECT count(*) FROM activity_report WHERE id = :id").param("id", UUID.fromString(id)).query(Long.class).single()).isZero();
	}

	@Test
	void dropsAreAddedUpPerAppDayAndReasonOnlyForTheUsersApps() throws Exception {
		UUID stranger = UUID.randomUUID();
		drops("{\"items\":[{\"appId\":\"" + app + "\",\"reason\":\"too_large\",\"count\":2},{\"appId\":\"" + app + "\",\"reason\":\"too_large\",\"count\":3},"
				+ "{\"appId\":\"" + app + "\",\"reason\":\"feed_timeout\",\"count\":1},{\"appId\":\"" + stranger + "\",\"reason\":\"too_large\",\"count\":9}]}")
			.andExpect(status().isNoContent());
		drops("{\"items\":[{\"appId\":\"" + app + "\",\"reason\":\"too_large\",\"count\":1}]}").andExpect(status().isNoContent());
		staff(get("/admin/api/v1/apps/{a}/activity-drops", app), "VIEWER").andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2))
			.andExpect(jsonPath("$[?(@.reason=='too_large')].count").value(6)).andExpect(jsonPath("$[?(@.reason=='feed_timeout')].count").value(1));
		staff(get("/admin/api/v1/apps/{a}/activity-drops", stranger), "VIEWER").andExpect(jsonPath("$.length()").value(0));
		staff(get("/admin/api/v1/apps/{a}/activity-drops", app).param("days", "91"), "VIEWER").andExpect(status().isBadRequest());
	}

	@Test
	void badDropsAreRefused() throws Exception {
		drops("{\"items\":[{\"appId\":\"" + app + "\",\"reason\":\"boring\",\"count\":0}]}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields['items[0].reason']").exists()).andExpect(jsonPath("$.fields['items[0].count']").exists());
		drops("{\"items\":[{\"appId\":\"" + app + "\",\"reason\":\"too_large\",\"count\":1001}]}").andExpect(status().isBadRequest());
		StringBuilder many = new StringBuilder("{\"items\":[");
		for (int i = 0; i < 51; i++) {
			many.append(i == 0 ? "" : ",").append("{\"appId\":\"").append(app).append("\",\"reason\":\"too_large\",\"count\":1}");
		}
		drops(many.append("]}").toString()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.items").exists());
		drops("{}").andExpect(status().isBadRequest());
	}

	@Test
	void theReportListPagesWithACursor() throws Exception {
		for (int i = 0; i < 20; i++) {
			report(reportBody("SPAM")).andExpect(status().isCreated());
		}
		UUID other = UUID.randomUUID();
		jdbc.sql("INSERT INTO app_user (id, status, created_at, updated_at) VALUES (:id, 'ACTIVE', now(), now())").param("id", other).update();
		jdbc.sql("INSERT INTO app_user_alias (app_id, alias, user_id, created_at) VALUES (:a, :al, :u, now())")
			.param("a", app).param("al", "u_p_" + UUID.randomUUID().toString().replace("-", "")).param("u", other).update();
		for (int i = 0; i < 20; i++) {
			mvc.perform(post("/api/v1/activity-reports").header("X-User-Id", other.toString()).contentType(MediaType.APPLICATION_JSON).content(reportBody("OTHER")))
				.andExpect(status().isCreated());
		}
		jdbc.sql("UPDATE activity_report SET created_at = created_at - interval '2 days' WHERE app_id = :a").param("a", app).update();
		for (int i = 0; i < 15; i++) {
			report(reportBody("SPAM")).andExpect(status().isCreated());
		}
		String first = staff(get("/admin/api/v1/activity-reports").param("appId", app.toString()), "VIEWER")
			.andExpect(jsonPath("$.items.length()").value(50)).andReturn().getResponse().getContentAsString();
		String cursor = JsonPath.read(first, "$.nextCursor");
		staff(get("/admin/api/v1/activity-reports").param("appId", app.toString()).param("cursor", cursor), "VIEWER")
			.andExpect(jsonPath("$.items.length()").value(5)).andExpect(jsonPath("$.nextCursor").doesNotExist());
		staff(get("/admin/api/v1/activity-reports").param("cursor", "nonsense"), "VIEWER").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields.cursor").exists());
		staff(get("/admin/api/v1/activity-reports").param("status", "CLOSED"), "VIEWER").andExpect(status().isBadRequest());
	}

}
