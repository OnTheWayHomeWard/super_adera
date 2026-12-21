package app.adera.user;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.user.admin.AuditClient;
import app.adera.user.auth.KratosClient;
import app.adera.user.auth.KratosClient.SessionDevice;
import app.adera.user.auth.KratosClient.SessionInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;

/** Biometric sign-in support: the user's sessions (list, keep this one, sign other devices out) and staff "sign out everywhere". */
@SpringBootTest(properties = { "adera.user.storage.type=memory", "adera.user.alias-hmac-secret=alias-test-secret",
		"adera.user.internal-secret=int-secret", "adera.user.gateway-secret=gw-secret" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SessionApiTests {

	private static final String TOKEN = "Bearer ory_st_this-phone";
	private static final UUID STAFF = UUID.randomUUID();

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	KratosClient kratos;

	@MockitoBean
	AuditClient audit;

	private static <T extends AbstractMockHttpServletRequestBuilder<T>> T me(T request, UUID user) {
		return request.header("X-Gateway-Secret", "gw-secret").header("X-User-Id", user.toString()).header("Authorization", TOKEN);
	}

	private static <T extends AbstractMockHttpServletRequestBuilder<T>> T staff(T request, String role) {
		return request.header("X-Gateway-Secret", "gw-secret").header("X-Staff-Id", STAFF.toString()).header("X-Staff-Role", role);
	}

	private static SessionInfo session(String id, UUID user, String expiresAt, String userAgent) {
		return new SessionInfo(id, user, true, "2026-12-01T08:00:00Z", expiresAt, "aal1", List.of("code"),
				List.of(new SessionDevice("196.188.1.2", userAgent, "Addis Ababa, ET")));
	}

	private UUID user() {
		UUID id = UUID.randomUUID();
		jdbc.sql("INSERT INTO app_user (id, email, created_at, updated_at) VALUES (:id, :email, now(), now())")
			.param("id", id).param("email", "s-" + id + "@example.com").update();
		return id;
	}

	@Test
	void listsMySessionsWithThisDeviceFirst() throws Exception {
		UUID u = UUID.randomUUID();
		SessionInfo here = session("s-here", u, "2027-01-20T08:00:00Z", "Adera/1.4 (iPhone)");
		SessionInfo other = session("s-old", u, "2027-01-02T08:00:00Z", "Adera/1.3 (Android)");
		when(kratos.currentSession(TOKEN)).thenReturn(Optional.of(here));
		when(kratos.activeSessions(u)).thenReturn(List.of(other, here));
		mvc.perform(me(get("/api/v1/me/sessions"), u)).andExpect(status().isOk())
			.andExpect(jsonPath("$.current").value("s-here"))
			.andExpect(jsonPath("$.sessions[0].id").value("s-here")).andExpect(jsonPath("$.sessions[0].current").value(true))
			.andExpect(jsonPath("$.sessions[1].current").value(false))
			.andExpect(jsonPath("$.sessions[1].device.userAgent").value("Adera/1.3 (Android)"))
			.andExpect(jsonPath("$.sessions[0].methods[0]").value("code"));
	}

	@Test
	void extendingKeepsThisSessionAndSaysWhetherTheExpiryMoved() throws Exception {
		UUID u = UUID.randomUUID();
		when(kratos.currentSession(TOKEN)).thenReturn(Optional.of(session("s1", u, "2027-01-01T00:00:00Z", "ua")));
		when(kratos.extendSession("s1")).thenReturn(Optional.of(session("s1", u, "2027-01-21T00:00:00Z", "ua")));
		mvc.perform(me(post("/api/v1/me/sessions/current/extend"), u)).andExpect(status().isOk())
			.andExpect(jsonPath("$.expiresAt").value("2027-01-21T00:00:00Z")).andExpect(jsonPath("$.extended").value(true));

		when(kratos.extendSession("s1")).thenReturn(Optional.of(session("s1", u, "2027-01-01T00:00:00Z", "ua")));
		mvc.perform(me(post("/api/v1/me/sessions/current/extend"), u)).andExpect(jsonPath("$.extended").value(false));
	}

	@Test
	void anExpiredOrForeignTokenIsUnauthorized() throws Exception {
		UUID u = UUID.randomUUID();
		when(kratos.currentSession(TOKEN)).thenReturn(Optional.empty());
		mvc.perform(me(post("/api/v1/me/sessions/current/extend"), u)).andExpect(status().isUnauthorized());
		// a token of somebody else than the user the gateway vouched for
		when(kratos.currentSession(TOKEN)).thenReturn(Optional.of(session("s1", UUID.randomUUID(), "2027-01-01T00:00:00Z", "ua")));
		mvc.perform(me(get("/api/v1/me/sessions"), u)).andExpect(status().isUnauthorized());
		// no bearer token at all
		mvc.perform(get("/api/v1/me/sessions").header("X-Gateway-Secret", "gw-secret").header("X-User-Id", u.toString()))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void signingOutAnotherDeviceOnlyWorksForMyOwnSessions() throws Exception {
		UUID u = UUID.randomUUID();
		when(kratos.currentSession(TOKEN)).thenReturn(Optional.of(session("here", u, "2027-01-01T00:00:00Z", "ua")));
		when(kratos.activeSessions(u)).thenReturn(List.of(session("here", u, "x", "ua"), session("lost-phone", u, "x", "ua")));
		mvc.perform(me(delete("/api/v1/me/sessions/lost-phone"), u)).andExpect(status().isOk()).andExpect(jsonPath("$.revoked").value(true));
		verify(kratos).revokeSession("lost-phone");
		mvc.perform(me(delete("/api/v1/me/sessions/somebody-elses"), u)).andExpect(status().isNotFound());
		verify(kratos, never()).revokeSession("somebody-elses");
		mvc.perform(me(delete("/api/v1/me/sessions/here"), u)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("use_logout_for_this_device"));
	}

	@Test
	void signOutEverywhereElseKeepsThisDevice() throws Exception {
		UUID u = UUID.randomUUID();
		when(kratos.currentSession(TOKEN)).thenReturn(Optional.of(session("here", u, "x", "ua")));
		when(kratos.activeSessions(u)).thenReturn(List.of(session("here", u, "x", "ua"), session("a", u, "x", "ua"), session("b", u, "x", "ua")));
		mvc.perform(me(delete("/api/v1/me/sessions/others"), u)).andExpect(status().isOk()).andExpect(jsonPath("$.revoked").value(2));
		verify(kratos).revokeSession("a");
		verify(kratos).revokeSession("b");
		verify(kratos, never()).revokeSession("here");
	}

	@Test
	void staffCanSeeSessionsAndSignAUserOutEverywhereWithAReason() throws Exception {
		UUID u = user();
		when(kratos.activeSessions(u)).thenReturn(List.of(session("a", u, "x", "Adera/1.4 (iPhone)")));
		mvc.perform(staff(get("/admin/api/v1/users/{id}/sessions", u), "VIEWER")).andExpect(status().isOk())
			.andExpect(jsonPath("$.sessions[0].userAgent").value("Adera/1.4 (iPhone)"))
			.andExpect(jsonPath("$.sessions[0].ipAddress").doesNotExist());
		mvc.perform(staff(get("/admin/api/v1/users/{id}/sessions", u), "ADMIN")).andExpect(jsonPath("$.sessions[0].ipAddress").value("196.188.1.2"));

		mvc.perform(staff(post("/admin/api/v1/users/{id}/sessions/revoke", u), "VIEWER").contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\":\"lost phone\"}")).andExpect(status().isForbidden());
		mvc.perform(staff(post("/admin/api/v1/users/{id}/sessions/revoke", u), "ADMIN").contentType(MediaType.APPLICATION_JSON)
			.content("{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.reason").exists());
		mvc.perform(staff(post("/admin/api/v1/users/{id}/sessions/revoke", u), "ADMIN").contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\":\"lost phone, called support\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.revokedSessions").value(1));
		verify(kratos).revokeSessions(u);
		verify(audit).record(eq(STAFF.toString()), eq("ADMIN"), eq("user.sessions.revoke"), eq("app_user"), eq(u.toString()),
				any(Map.class), any());
		mvc.perform(staff(post("/admin/api/v1/users/{id}/sessions/revoke", UUID.randomUUID()), "ADMIN").contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\":\"lost phone\"}")).andExpect(status().isNotFound());
	}

}
