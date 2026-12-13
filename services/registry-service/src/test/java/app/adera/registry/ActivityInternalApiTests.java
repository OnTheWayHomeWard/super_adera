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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** GET /internal/activity-settings: what user-service reads (and caches) to decide the activity sources of a user. */
@SpringBootTest(properties = { "adera.registry.storage.type=memory", "adera.registry.internal-secret=int-secret", "adera.registry.gateway-secret=gw-secret" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ActivityInternalApiTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper mapper;

	@MockitoBean
	KratosClient kratos;

	private static <T extends AbstractMockHttpServletRequestBuilder<T>> T staff(T request) {
		return request.header("X-Gateway-Secret", "gw-secret").header("X-Staff-Id", UUID.randomUUID().toString()).header("X-Staff-Role", Role.ADMIN.name())
			.contentType(MediaType.APPLICATION_JSON);
	}

	private UUID createApp() throws Exception {
		String slug = "ai-" + UUID.randomUUID().toString().substring(0, 8);
		String res = mvc.perform(staff(post("/admin/api/v1/apps")).content(mapper.writeValueAsString(Map.of("slug", slug, "name", Map.of("en", "App " + slug, "am", "አፕ")))))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return UUID.fromString(JsonPath.read(res, "$.id"));
	}

	@Test
	void onlyOtherServicesMayRead() throws Exception {
		mvc.perform(get("/internal/activity-settings")).andExpect(status().isUnauthorized());
		mvc.perform(get("/internal/activity-settings").header("X-Internal-Secret", "wrong")).andExpect(status().isUnauthorized());
		mvc.perform(get("/internal/activity-settings").header("X-Gateway-Secret", "gw-secret")).andExpect(status().isUnauthorized());
	}

	@Test
	void listsConfiguredAppsWithTheStaffGrantAndTheGlobalSwitch() throws Exception {
		UUID configured = createApp();
		UUID unconfigured = createApp();
		mvc.perform(staff(put("/admin/api/v1/apps/{id}/activity-settings", configured)).content(
				"{\"enabled\":true,\"allowedTypes\":[\"yes_no\"],\"feedUrl\":\"https://p.example.com/feed\",\"answerUrl\":\"https://p.example.com/answer\"}"))
			.andExpect(status().isOk());
		String path = "$.apps[?(@.appId=='" + configured + "')]";
		mvc.perform(get("/internal/activity-settings").header("X-Internal-Secret", "int-secret")).andExpect(status().isOk())
			.andExpect(jsonPath("$.killAll").value(false))
			.andExpect(jsonPath(path + ".enabled").value(true)).andExpect(jsonPath(path + ".killed").value(false))
			.andExpect(jsonPath(path + ".status").value("DRAFT")).andExpect(jsonPath(path + ".name.am").value("አፕ"))
			.andExpect(jsonPath(path + ".allowedTypes[0]").value("yes_no")).andExpect(jsonPath(path + ".maxCards").value(3))
			.andExpect(jsonPath(path + ".feedUrl").value("https://p.example.com/feed"))
			.andExpect(jsonPath(path + ".activityPostGranted").value(false))
			.andExpect(jsonPath("$.apps[?(@.appId=='" + unconfigured + "')]").isEmpty());

		mvc.perform(staff(put("/admin/api/v1/apps/{id}/capabilities/activity.post", configured)).content("{\"state\":\"GRANTED\"}")).andExpect(status().isOk());
		mvc.perform(staff(post("/admin/api/v1/apps/{id}/activities/kill", configured)).content("{\"reason\":\"test kill\"}")).andExpect(status().isOk());
		mvc.perform(get("/internal/activity-settings").header("X-Internal-Secret", "int-secret"))
			.andExpect(jsonPath(path + ".activityPostGranted").value(true)).andExpect(jsonPath(path + ".killed").value(true));
	}

}
