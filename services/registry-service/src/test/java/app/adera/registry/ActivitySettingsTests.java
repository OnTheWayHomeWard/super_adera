package app.adera.registry;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import app.adera.registry.auth.KratosClient;
import app.adera.registry.auth.Role;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Activities (docs section 17): staff settings with MERGE semantics, the per-app and global kill switches, and the internal list. */
@SpringBootTest(properties = { "adera.registry.storage.type=memory" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ActivitySettingsTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper mapper;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	KratosClient kratos;

	@AfterEach
	void globalSwitchBackOn() {
		jdbc.sql("UPDATE activity_global SET kill_all = false, reason = NULL WHERE id = 1").update();
	}

	private static <T extends AbstractMockHttpServletRequestBuilder<T>> T as(T request, Role role) {
		return request.header("X-Staff-Id", UUID.randomUUID().toString()).header("X-Staff-Role", role.name());
	}

	private UUID createApp() throws Exception {
		String slug = "act-" + UUID.randomUUID().toString().substring(0, 8);
		String res = mvc.perform(as(post("/admin/api/v1/apps"), Role.ADMIN).contentType(MediaType.APPLICATION_JSON)
			.content(mapper.writeValueAsString(Map.of("slug", slug, "name", Map.of("en", "App " + slug))))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return UUID.fromString(JsonPath.read(res, "$.id"));
	}

	private ResultActions putSettings(UUID app, String body, Role role) throws Exception {
		return mvc.perform(as(put("/admin/api/v1/apps/{id}/activity-settings", app), role).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions postAs(String path, UUID app, String body, Role role) throws Exception {
		return mvc.perform(as(post(path, app), role).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	@Test
	void anAppWithoutSettingsShowsTheDefaults() throws Exception {
		UUID app = createApp();
		mvc.perform(as(get("/admin/api/v1/apps/{id}/activity-settings", app), Role.VIEWER)).andExpect(status().isOk())
			.andExpect(jsonPath("$.appId").value(app.toString())).andExpect(jsonPath("$.enabled").value(false))
			.andExpect(jsonPath("$.allowedTypes.length()").value(0)).andExpect(jsonPath("$.maxCards").value(3))
			.andExpect(jsonPath("$.maxHours").value(24)).andExpect(jsonPath("$.minRefreshSeconds").value(120))
			.andExpect(jsonPath("$.maxCardBytes").value(4096)).andExpect(jsonPath("$.killed").value(false));
		mvc.perform(as(get("/admin/api/v1/apps/{id}", app), Role.VIEWER)).andExpect(jsonPath("$.activitySettings").doesNotExist());
		mvc.perform(as(get("/admin/api/v1/apps/{id}/activity-settings", UUID.randomUUID()), Role.VIEWER)).andExpect(status().isNotFound());
	}

	@Test
	void settingsMergeAndNullPutsAFieldBackToItsDefault() throws Exception {
		UUID app = createApp();
		putSettings(app, "{\"enabled\":true,\"allowedTypes\":[\"rating\",\"yes_no\"],\"maxCards\":5,\"maxHours\":48,"
				+ "\"feedUrl\":\"https://p.example.com/feed\",\"answerUrl\":\"https://p.example.com/answer\"}", Role.ADMIN)
			.andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true))
			.andExpect(jsonPath("$.allowedTypes[0]").value("yes_no")).andExpect(jsonPath("$.allowedTypes[1]").value("rating"))
			.andExpect(jsonPath("$.maxCards").value(5)).andExpect(jsonPath("$.updatedAt").exists());
		// one field: the rest stays
		putSettings(app, "{\"maxHours\":72}", Role.ADMIN).andExpect(status().isOk())
			.andExpect(jsonPath("$.maxHours").value(72)).andExpect(jsonPath("$.maxCards").value(5)).andExpect(jsonPath("$.enabled").value(true))
			.andExpect(jsonPath("$.feedUrl").value("https://p.example.com/feed"));
		// null: back to the default
		putSettings(app, "{\"maxCards\":null,\"answerUrl\":null}", Role.ADMIN).andExpect(status().isOk())
			.andExpect(jsonPath("$.maxCards").value(3)).andExpect(jsonPath("$.answerUrl").doesNotExist()).andExpect(jsonPath("$.maxHours").value(72));
		mvc.perform(as(get("/admin/api/v1/apps/{id}", app), Role.VIEWER)).andExpect(jsonPath("$.activitySettings.maxHours").value(72));
		// the audit entry has the merged values
		mvc.perform(as(get("/admin/api/v1/audit").param("action", "activities.set").param("appId", app.toString()), Role.ADMIN))
			.andExpect(jsonPath("$[0].meta.maxHours").value(72)).andExpect(jsonPath("$[0].meta.maxCards").value(3))
			.andExpect(jsonPath("$[0].meta.allowedTypes.length()").value(2));
	}

	@Test
	void badValuesAreRefusedPerFieldAndChangeNothing() throws Exception {
		UUID app = createApp();
		putSettings(app, "{\"allowedTypes\":[\"yes_no\",\"poll\"]}", Role.ADMIN).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("validation_failed")).andExpect(jsonPath("$.fields.allowedTypes").exists());
		putSettings(app, "{\"maxCards\":11,\"maxHours\":0,\"minRefreshSeconds\":10,\"maxCardBytes\":9000}", Role.ADMIN).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields.maxCards").exists()).andExpect(jsonPath("$.fields.maxHours").exists())
			.andExpect(jsonPath("$.fields.minRefreshSeconds").exists()).andExpect(jsonPath("$.fields.maxCardBytes").exists());
		putSettings(app, "{\"feedUrl\":\"http://p.example.com/feed\"}", Role.ADMIN).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.feedUrl").exists());
		putSettings(app, "{\"killed\":false}", Role.ADMIN).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.killed").value("unknown field"));
		putSettings(app, "{\"feedUrl\":\"http://127.0.0.1:9999/feed\"}", Role.ADMIN).andExpect(status().isOk());
		putSettings(app, "{\"enabled\":true}", Role.VIEWER).andExpect(status().isForbidden());
		mvc.perform(as(get("/admin/api/v1/apps/{id}/activity-settings", app), Role.VIEWER)).andExpect(jsonPath("$.enabled").value(false))
			.andExpect(jsonPath("$.allowedTypes.length()").value(0));
	}

	@Test
	void killNeedsAReasonAndUnkillKeepsTheSettings() throws Exception {
		UUID app = createApp();
		putSettings(app, "{\"enabled\":true,\"allowedTypes\":[\"info\"]}", Role.ADMIN).andExpect(status().isOk());
		postAs("/admin/api/v1/apps/{id}/activities/kill", app, "{}", Role.ADMIN).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.reason").exists());
		postAs("/admin/api/v1/apps/{id}/activities/kill", app, "{\"reason\":\"x\"}", Role.ADMIN).andExpect(status().isBadRequest());
		postAs("/admin/api/v1/apps/{id}/activities/kill", app, "{\"reason\":\"spam cards\"}", Role.VIEWER).andExpect(status().isForbidden());
		postAs("/admin/api/v1/apps/{id}/activities/kill", app, "{\"reason\":\"spam cards\"}", Role.ADMIN).andExpect(status().isOk())
			.andExpect(jsonPath("$.killed").value(true)).andExpect(jsonPath("$.killReason").value("spam cards"))
			.andExpect(jsonPath("$.killedAt").exists()).andExpect(jsonPath("$.killedBy").exists()).andExpect(jsonPath("$.enabled").value(true));
		// changing the settings does not lift the kill switch
		putSettings(app, "{\"maxCards\":2}", Role.ADMIN).andExpect(jsonPath("$.killed").value(true));
		postAs("/admin/api/v1/apps/{id}/activities/unkill", app, "{\"reason\":\"partner fixed it\"}", Role.ADMIN).andExpect(status().isOk())
			.andExpect(jsonPath("$.killed").value(false)).andExpect(jsonPath("$.killReason").doesNotExist())
			.andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.maxCards").value(2));
		mvc.perform(as(get("/admin/api/v1/audit").param("appId", app.toString()), Role.ADMIN))
			.andExpect(jsonPath("$[0].action").value("activities.unkill")).andExpect(jsonPath("$[0].meta.killReason").value("spam cards"))
			.andExpect(jsonPath("$[1].action").value("activities.set")).andExpect(jsonPath("$[2].action").value("activities.kill"));
	}

	@Test
	void anAppNeverConfiguredCanStillBeKilled() throws Exception {
		UUID app = createApp();
		postAs("/admin/api/v1/apps/{id}/activities/kill", app, "{\"reason\":\"abuse report\"}", Role.ADMIN).andExpect(status().isOk())
			.andExpect(jsonPath("$.killed").value(true)).andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.maxCards").value(3));
	}

	@Test
	void onlyASuperAdminSwitchesEverythingOff() throws Exception {
		mvc.perform(as(get("/admin/api/v1/activity-settings/global"), Role.VIEWER)).andExpect(status().isOk()).andExpect(jsonPath("$.killAll").value(false));
		mvc.perform(as(put("/admin/api/v1/activity-settings/global"), Role.ADMIN).contentType(MediaType.APPLICATION_JSON)
			.content("{\"killAll\":true,\"reason\":\"incident\"}")).andExpect(status().isForbidden());
		mvc.perform(as(put("/admin/api/v1/activity-settings/global"), Role.SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
			.content("{\"killAll\":true}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.reason").exists());
		mvc.perform(as(put("/admin/api/v1/activity-settings/global"), Role.SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
			.content("{\"killAll\":\"yes\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.killAll").exists());
		mvc.perform(as(put("/admin/api/v1/activity-settings/global"), Role.SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
			.content("{\"killAll\":true,\"reason\":\"incident 42\"}")).andExpect(status().isOk())
			.andExpect(jsonPath("$.killAll").value(true)).andExpect(jsonPath("$.reason").value("incident 42")).andExpect(jsonPath("$.updatedBy").exists());
		mvc.perform(as(get("/admin/api/v1/audit").param("action", "activities.global_kill"), Role.ADMIN))
			.andExpect(jsonPath("$[0].meta.killAll").value(true)).andExpect(jsonPath("$[0].meta.reason").value("incident 42"));
		mvc.perform(as(put("/admin/api/v1/activity-settings/global"), Role.SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
			.content("{\"killAll\":false}")).andExpect(status().isOk()).andExpect(jsonPath("$.killAll").value(false));
	}

}
