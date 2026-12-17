package app.adera.partner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.partner.auth.KratosClient;
import app.adera.partner.client.Mailer;
import app.adera.partner.client.RegistryClient;
import app.adera.partner.client.UserServiceClient;
import app.adera.partner.common.ApiException;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Staff and portal APIs end to end inside the service (real Postgres; Kratos, registry, user-service and email mocked). */
@SpringBootTest(properties = { "adera.partner.storage.type=memory", "adera.partner.gateway-secret=gw-secret", "adera.partner.internal-secret=int-secret" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PartnerApiTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper mapper;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	KratosClient kratos;

	@MockitoBean
	RegistryClient registry;

	@MockitoBean
	UserServiceClient users;

	@MockitoBean
	Mailer mailer;

	private final UUID staffId = UUID.randomUUID();

	@BeforeEach
	void mocks() {
		when(kratos.createIdentity(anyString(), anyString(), any())).thenAnswer(inv -> UUID.randomUUID());
		when(mailer.invite(anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(true);
		when(registry.app(any())).thenAnswer(inv -> Optional.of(Map.of("appId", inv.getArgument(0).toString(), "slug", "x", "status", "LIVE")));
		when(registry.apps(any())).thenAnswer(inv -> ((java.util.Collection<UUID>) inv.getArgument(0)).stream()
			.map(id -> new RegistryClient.AppSummary(id, "app-" + id.toString().substring(0, 4), Map.of("en", "App"), "LIVE", null)).toList());
	}

	private <T extends AbstractMockHttpServletRequestBuilder<T>> T staff(T r, String role) {
		return r.header("X-Gateway-Secret", "gw-secret").header("X-Staff-Id", staffId.toString()).header("X-Staff-Role", role)
			.contentType(MediaType.APPLICATION_JSON);
	}

	private <T extends AbstractMockHttpServletRequestBuilder<T>> T staff(T r) {
		return staff(r, "ADMIN");
	}

	private static <T extends AbstractMockHttpServletRequestBuilder<T>> T portal(T r, Map<String, Object> member) {
		return r.header("X-Gateway-Secret", "gw-secret").header("X-Partner-User-Id", member.get("memberId").toString())
			.header("X-Partner-Id", member.get("partnerId").toString()).contentType(MediaType.APPLICATION_JSON);
	}

	private String json(Object o) {
		return mapper.writeValueAsString(o);
	}

	private String body(ResultActions r) throws Exception {
		return r.andReturn().getResponse().getContentAsString();
	}

	/** A partner with an owner and n linked apps; returns {partnerId, memberId (owner), apps}. */
	private Map<String, Object> partner(int apps) throws Exception {
		String email = "owner-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
		String res = body(mvc.perform(staff(post("/admin/api/v1/partners")).content(json(Map.of(
				"company", Map.of("legalName", "Selam Rides PLC", "country", "et", "email", "info@selam.example.com"),
				"owner", Map.of("name", "Selam Owner", "email", email)))))
			.andExpect(status().isCreated()));
		String partnerId = JsonPath.read(res, "$.id");
		String ownerId = JsonPath.read(res, "$.owner.memberId");
		List<String> appIds = new java.util.ArrayList<>();
		for (int i = 0; i < apps; i++) {
			UUID app = UUID.randomUUID();
			mvc.perform(staff(put("/admin/api/v1/partners/{id}/apps/{app}", partnerId, app))).andExpect(status().isOk());
			appIds.add(app.toString());
		}
		return Map.of("partnerId", partnerId, "memberId", ownerId, "apps", appIds, "email", email);
	}

	private Map<String, Object> addMember(Map<String, Object> owner, String app, String role) throws Exception {
		String res = body(mvc.perform(portal(post("/partner/api/v1/team"), owner).content(json(Map.of("name", role + " person",
				"email", role.toLowerCase() + "-" + UUID.randomUUID().toString().substring(0, 6) + "@example.com",
				"access", List.of(Map.of("appId", app, "role", role)))))).andExpect(status().isCreated()));
		return Map.of("memberId", JsonPath.read(res, "$.memberId"), "partnerId", owner.get("partnerId"));
	}

	// ------------------------------------------------------------------------------------------------------------ staff

	@Test
	void staffCreateValidateListAndRoles() throws Exception {
		mvc.perform(staff(post("/admin/api/v1/partners")).content(json(Map.of("company", Map.of("country", "Ethiopia"), "owner", Map.of("email", "nope")))))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("validation_failed"))
			.andExpect(jsonPath("$.fields['company.legalName']").exists()).andExpect(jsonPath("$.fields['company.country']").exists());
		mvc.perform(staff(post("/admin/api/v1/partners"), "VIEWER").content(json(Map.of()))).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error").value("insufficient_role"));

		Map<String, Object> p = partner(1);
		String id = (String) p.get("partnerId");
		mvc.perform(staff(get("/admin/api/v1/partners/{id}", id), "VIEWER")).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.kycStatus").value("PENDING"))
			.andExpect(jsonPath("$.company.country").value("ET")).andExpect(jsonPath("$.owner.email").value(p.get("email")))
			.andExpect(jsonPath("$.owner.invitedAt").exists()).andExpect(jsonPath("$.apps.length()").value(1))
			.andExpect(jsonPath("$.memberCount").value(1)).andExpect(jsonPath("$.documents.requested").value(0));
		verify(registry, atLeastOnce()).audit(any(), eq("partner.create"), eq("partner"), eq(id), any());

		mvc.perform(staff(get("/admin/api/v1/partners?q=selam&limit=1"))).andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.nextCursor").exists());
		mvc.perform(staff(patch("/admin/api/v1/partners/{id}", id)).content(json(Map.of("tradeName", "Selam", "website", "ftp://x"))))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.website").exists());
		mvc.perform(staff(patch("/admin/api/v1/partners/{id}", id)).content(json(Map.of("tradeName", "Selam", "taxId", "0012345678"))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.company.tradeName").value("Selam")).andExpect(jsonPath("$.company.taxId").value("0012345678"));
		mvc.perform(staff(put("/admin/api/v1/partners/{id}/kyc", id)).content(json(Map.of("status", "REJECTED"))))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.note").exists());
		mvc.perform(staff(put("/admin/api/v1/partners/{id}/kyc", id)).content(json(Map.of("status", "VERIFIED", "note", "licence checked"))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.kycStatus").value("VERIFIED")).andExpect(jsonPath("$.kyc.decidedBy").value(staffId.toString()));

		// an app belongs to at most one partner
		String app = ((List<String>) p.get("apps")).get(0);
		String other = (String) partner(0).get("partnerId");
		mvc.perform(staff(put("/admin/api/v1/partners/{id}/apps/{app}", other, app))).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("app_taken"));
		mvc.perform(get("/internal/app-partner/{app}", app).header("X-Internal-Secret", "int-secret")).andExpect(jsonPath("$.partnerId").value(id))
			.andExpect(jsonPath("$.partnerStatus").value("ACTIVE")).andExpect(jsonPath("$.kycStatus").exists());
		mvc.perform(staff(get("/admin/api/v1/partners?appId={app}", app))).andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(id));
		mvc.perform(staff(get("/admin/api/v1/partners?kycStatus=VERIFIED&appId={app}", app))).andExpect(jsonPath("$.items.length()").value(1));
		mvc.perform(staff(get("/admin/api/v1/partners?kycStatus=REJECTED&appId={app}", app))).andExpect(jsonPath("$.items.length()").value(0));
		mvc.perform(get("/internal/app-partner/{app}", UUID.randomUUID()).header("X-Internal-Secret", "int-secret")).andExpect(jsonPath("$.partnerId").isEmpty());
		org.mockito.Mockito.doReturn(Optional.empty()).when(registry).app(any());
		mvc.perform(staff(put("/admin/api/v1/partners/{id}/apps/{app}", other, UUID.randomUUID()))).andExpect(status().isNotFound());
	}

	@Test
	void kratosRefusalLeavesNothingAndAuditFailureUndoes() throws Exception {
		when(kratos.createIdentity(eq("taken@example.com"), anyString(), any()))
			.thenThrow(new ApiException(409, "email_taken", Map.of("email", "taken")));
		long before = jdbc.sql("SELECT count(*) FROM partner").query(Long.class).single();
		mvc.perform(staff(post("/admin/api/v1/partners")).content(json(Map.of("company", Map.of("legalName", "X", "country", "ET"),
				"owner", Map.of("name", "X", "email", "taken@example.com"))))).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("email_taken"));
		UUID identity = UUID.randomUUID();
		when(kratos.createIdentity(eq("audit@example.com"), anyString(), any())).thenReturn(identity);
		doThrow(new ApiException(503, "audit_unavailable")).when(registry).audit(any(), eq("partner.create"), any(), any(), any());
		mvc.perform(staff(post("/admin/api/v1/partners")).content(json(Map.of("company", Map.of("legalName", "X", "country", "ET"),
				"owner", Map.of("name", "X", "email", "audit@example.com"))))).andExpect(status().isServiceUnavailable());
		verify(kratos).deleteIdentity(identity);
		assertThat(jdbc.sql("SELECT count(*) FROM partner").query(Long.class).single()).isEqualTo(before);
	}

	// ------------------------------------------------------------------------------------------------------------ gateway check

	@Test
	void forwardAuthOutcomes() throws Exception {
		Map<String, Object> p = partner(1);
		UUID identity = jdbc.sql("SELECT identity_id FROM partner_member WHERE id = :id").param("id", UUID.fromString((String) p.get("memberId")))
			.query(UUID.class).single();
		String auth = "Bearer tok";
		when(kratos.whoami(eq(auth), any())).thenReturn(new KratosClient.WhoamiResult(KratosClient.Outcome.INVALID, null));
		mvc.perform(get("/internal/auth/partner").header("X-Gateway-Secret", "gw-secret").header("Authorization", auth))
			.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("not_signed_in"));
		when(kratos.whoami(eq(auth), any())).thenReturn(new KratosClient.WhoamiResult(KratosClient.Outcome.MFA_REQUIRED, null));
		mvc.perform(get("/internal/auth/partner").header("X-Gateway-Secret", "gw-secret").header("Authorization", auth))
			.andExpect(jsonPath("$.error").value("aal2_required"));
		when(kratos.whoami(eq(auth), any())).thenReturn(new KratosClient.WhoamiResult(KratosClient.Outcome.VALID,
				new KratosClient.Session(UUID.randomUUID(), identity, "default", "aal2")));
		mvc.perform(get("/internal/auth/partner").header("X-Gateway-Secret", "gw-secret").header("Authorization", auth))
			.andExpect(jsonPath("$.error").value("not_partner"));
		when(kratos.whoami(eq(auth), any())).thenReturn(new KratosClient.WhoamiResult(KratosClient.Outcome.VALID,
				new KratosClient.Session(UUID.randomUUID(), identity, "partner", "aal1")));
		mvc.perform(get("/internal/auth/partner").header("X-Gateway-Secret", "gw-secret").header("Authorization", auth))
			.andExpect(jsonPath("$.error").value("aal2_required"));
		when(kratos.whoami(eq(auth), any())).thenReturn(new KratosClient.WhoamiResult(KratosClient.Outcome.VALID,
				new KratosClient.Session(UUID.randomUUID(), identity, "partner", "aal2")));
		mvc.perform(get("/internal/auth/partner").header("X-Gateway-Secret", "gw-secret").header("Authorization", auth))
			.andExpect(status().isOk()).andExpect(header().string("X-Partner-User-Id", (String) p.get("memberId")))
			.andExpect(header().string("X-Partner-Id", (String) p.get("partnerId")));
		mvc.perform(get("/internal/auth/partner").header("Authorization", auth)).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error").value("unauthorized"));

		mvc.perform(staff(post("/admin/api/v1/partners/{id}/suspend", p.get("partnerId"))).content(json(Map.of())))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.reason").exists());
		mvc.perform(staff(post("/admin/api/v1/partners/{id}/suspend", p.get("partnerId"))).content(json(Map.of("reason", "unpaid fees"))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUSPENDED"));
		verify(kratos).revokeSessions(identity);
		mvc.perform(get("/internal/auth/partner").header("X-Gateway-Secret", "gw-secret").header("Authorization", auth))
			.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("suspended"));
		mvc.perform(portal(get("/partner/api/v1/me"), p)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("suspended"));
		mvc.perform(get("/internal/partner-access/{m}", p.get("memberId")).header("X-Internal-Secret", "int-secret"))
			.andExpect(jsonPath("$.partnerStatus").value("SUSPENDED"));
		mvc.perform(staff(post("/admin/api/v1/partners/{id}/unsuspend", p.get("partnerId"))).content(json(Map.of())))
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
		mvc.perform(get("/internal/auth/partner").header("X-Gateway-Secret", "gw-secret").header("Authorization", auth)).andExpect(status().isOk());
	}

	// ------------------------------------------------------------------------------------------------------------ portal

	@Test
	void meTeamAndRoles() throws Exception {
		Map<String, Object> owner = partner(2);
		List<String> apps = (List<String>) owner.get("apps");
		mvc.perform(portal(get("/partner/api/v1/me"), owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.member.role").value("OWNER")).andExpect(jsonPath("$.apps.length()").value(2))
			.andExpect(jsonPath("$.apps[0].role").value("OWNER")).andExpect(jsonPath("$.abilities['" + apps.get(0) + "']").isArray());

		Map<String, Object> viewer = addMember(owner, apps.get(0), "VIEWER");
		Map<String, Object> dev = addMember(owner, apps.get(0), "DEVELOPER");
		mvc.perform(portal(post("/partner/api/v1/team"), owner).content(json(Map.of("name", "x", "email", "x@example.com",
				"access", List.of(Map.of("appId", UUID.randomUUID().toString(), "role", "VIEWER")))))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields['access[0].appId']").exists());
		mvc.perform(portal(post("/partner/api/v1/team"), owner).content(json(Map.of("name", "x", "email", "y@example.com",
				"access", List.of(Map.of("appId", apps.get(0), "role", "OWNER")))))).andExpect(status().isBadRequest());

		mvc.perform(portal(get("/partner/api/v1/me"), viewer)).andExpect(jsonPath("$.member.role").value("MEMBER"))
			.andExpect(jsonPath("$.apps.length()").value(1)).andExpect(jsonPath("$.apps[0].role").value("VIEWER"));
		mvc.perform(portal(get("/partner/api/v1/team"), viewer)).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("owner_only"));
		mvc.perform(portal(get("/partner/api/v1/team"), owner)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
		mvc.perform(get("/internal/partner-access/{m}", dev.get("memberId")).header("X-Internal-Secret", "int-secret")).andExpect(status().isOk())
			.andExpect(jsonPath("$.owner").value(false)).andExpect(jsonPath("$.apps[0].role").value("DEVELOPER"))
			.andExpect(jsonPath("$.kycStatus").value("PENDING"));
		mvc.perform(get("/internal/partner-access/{m}", owner.get("memberId")).header("X-Internal-Secret", "int-secret"))
			.andExpect(jsonPath("$.apps.length()").value(2)).andExpect(jsonPath("$.apps[0].role").value("OWNER"))
			.andExpect(jsonPath("$.email").isNotEmpty()).andExpect(jsonPath("$.company.legalName").isNotEmpty()).andExpect(jsonPath("$.company.country").isNotEmpty());
		mvc.perform(get("/internal/partner-access/{m}", owner.get("memberId"))).andExpect(status().isUnauthorized());

		// change requests: VIEWER no, DEVELOPER yes; someone else's app 404
		Map<String, Object> req = Map.of("appId", apps.get(0), "type", "CAPABILITY_GRANT", "payload", Map.of("capability", "notify.sms"));
		mvc.perform(portal(post("/partner/api/v1/requests"), viewer).content(json(req))).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error").value("insufficient_role"));
		mvc.perform(portal(post("/partner/api/v1/requests"), dev).content(json(Map.of("appId", apps.get(1), "type", "STATUS", "payload", Map.of("target", "LIVE")))))
			.andExpect(status().isNotFound());
		doThrow(new ApiException(400, "validation_failed", Map.of("purpose", "required"))).when(registry).checkChange(any(), eq("CAPABILITY_GRANT"), eq(Map.of("capability", "user.full_name")));
		mvc.perform(portal(post("/partner/api/v1/requests"), dev).content(json(Map.of("appId", apps.get(0), "type", "CAPABILITY_GRANT", "payload",
				Map.of("capability", "user.full_name"))))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.purpose").value("required"));
		String created = body(mvc.perform(portal(post("/partner/api/v1/requests"), dev).content(json(req))).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.createdBy.name").value("DEVELOPER person")));
		String reqId = JsonPath.read(created, "$.id");
		mvc.perform(portal(get("/partner/api/v1/requests"), viewer)).andExpect(jsonPath("$.items[0].id").value(reqId));
		mvc.perform(portal(get("/partner/api/v1/requests/{id}", reqId), viewer)).andExpect(status().isOk());

		// removal: signed out, access gone
		mvc.perform(portal(delete("/partner/api/v1/team/{m}", viewer.get("memberId")), dev)).andExpect(status().isForbidden());
		mvc.perform(portal(delete("/partner/api/v1/team/{m}", viewer.get("memberId")), owner)).andExpect(status().isNoContent());
		verify(kratos, atLeastOnce()).deleteIdentity(any());
		mvc.perform(portal(get("/partner/api/v1/me"), viewer)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("not_partner"));
		mvc.perform(portal(get("/partner/api/v1/audit"), owner)).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("team.remove"));
		mvc.perform(portal(patch("/partner/api/v1/team/{m}", owner.get("memberId")), owner).content(json(Map.of("name", "x"))))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("owner_not_editable"));
		mvc.perform(portal(patch("/partner/api/v1/team/{m}", dev.get("memberId")), owner)
				.content(json(Map.of("access", List.of(Map.of("appId", apps.get(1), "role", "FINANCE")))))).andExpect(status().isOk())
			.andExpect(jsonPath("$.access[0].role").value("FINANCE"));
		mvc.perform(portal(get("/partner/api/v1/requests/{id}", reqId), dev)).andExpect(status().isNotFound());

		// company: owner contact fields only
		mvc.perform(portal(patch("/partner/api/v1/company"), owner).content(json(Map.of("legalName", "Other")))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields.legalName").value("unknown field"));
		mvc.perform(portal(patch("/partner/api/v1/company"), owner).content(json(Map.of("phone", "+251911000000")))).andExpect(status().isOk())
			.andExpect(jsonPath("$.company.phone").value("+251911000000"));
		mvc.perform(portal(patch("/partner/api/v1/company"), dev).content(json(Map.of("phone", "+251911000001")))).andExpect(status().isForbidden());
	}

	@Test
	void requestLifecycleWithStaff() throws Exception {
		Map<String, Object> owner = partner(1);
		String app = ((List<String>) owner.get("apps")).get(0);
		String id1 = JsonPath.read(body(mvc.perform(portal(post("/partner/api/v1/requests"), owner).content(json(Map.of("appId", app, "type", "notification_limits",
				"payload", Map.of("channel", "SMS", "maxPerDay", 500), "message", "campaign next week")))).andExpect(status().isCreated())), "$.id");
		String id2 = JsonPath.read(body(mvc.perform(portal(post("/partner/api/v1/requests"), owner).content(json(Map.of("appId", app, "type", "LISTING",
				"payload", Map.of("category", "travel"))))).andExpect(status().isCreated())), "$.id");

		mvc.perform(staff(get("/admin/api/v1/partner-requests?partnerId={p}", owner.get("partnerId")), "VIEWER")).andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.items[0].partner.legalName").value("Selam Rides PLC"))
			.andExpect(jsonPath("$.items[0].partnerName").value("Selam Rides PLC"));
		mvc.perform(staff(post("/admin/api/v1/partner-requests/{id}/decline", id1), "VIEWER").content(json(Map.of("reason", "no")))).andExpect(status().isForbidden());
		mvc.perform(staff(post("/admin/api/v1/partner-requests/{id}/decline", id1)).content(json(Map.of("reason", "no")))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields.reason").exists());
		mvc.perform(staff(post("/admin/api/v1/partner-requests/{id}/decline", id1)).content(json(Map.of("reason", "500 a day is too many for a new app"))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DECLINED"));
		mvc.perform(portal(get("/partner/api/v1/requests/{id}", id1), owner)).andExpect(jsonPath("$.decisionReason").value("500 a day is too many for a new app"))
			.andExpect(jsonPath("$.decidedBy").value("Adera"));
		mvc.perform(staff(post("/admin/api/v1/partner-requests/{id}/approve", id1)).content(json(Map.of()))).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("not_pending"));

		// applying fails: stays PENDING with the reason
		doThrow(new ApiException(400, "validation_failed", Map.of("categories", "bad"))).when(registry).applyChange(any(), eq("LISTING"), any(), any());
		mvc.perform(staff(post("/admin/api/v1/partner-requests/{id}/approve", id2)).content(json(Map.of()))).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("apply_failed")).andExpect(jsonPath("$.fields.reason").value("validation_failed"));
		mvc.perform(staff(get("/admin/api/v1/partner-requests/{id}", id2))).andExpect(jsonPath("$.status").value("PENDING"))
			.andExpect(jsonPath("$.applyError.reason").value("validation_failed"));
		reset(registry);
		mocks();
		mvc.perform(staff(post("/admin/api/v1/partner-requests/{id}/messages", id2)).content(json(Map.of("text", "Which category exactly?"))))
			.andExpect(status().isOk());
		mvc.perform(portal(post("/partner/api/v1/requests/{id}/messages", id2), owner).content(json(Map.of("text", "travel")))).andExpect(status().isOk())
			.andExpect(jsonPath("$.messages.length()").value(2)).andExpect(jsonPath("$.messages[0].from").value("STAFF"))
			.andExpect(jsonPath("$.messages[0].authorId").doesNotExist());
		mvc.perform(staff(post("/admin/api/v1/partner-requests/{id}/approve", id2)).content(json(Map.of("note", "ok")))).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.decidedBy").value(staffId.toString()));
		verify(registry).applyChange(eq(UUID.fromString(app)), eq("LISTING"), eq(Map.of("category", "travel")),
				org.mockito.ArgumentMatchers.argThat(a -> a.id().equals(staffId)));
		mvc.perform(portal(post("/partner/api/v1/requests/{id}/cancel", id2), owner)).andExpect(status().isConflict());
		mvc.perform(staff(get("/admin/api/v1/partner-requests"))).andExpect(status().isOk());
		mvc.perform(staff(get("/admin/api/v1/partner-requests?status=nope"))).andExpect(status().isBadRequest());
	}

	@Test
	void documents() throws Exception {
		Map<String, Object> owner = partner(1);
		String pid = (String) owner.get("partnerId");
		String type = JsonPath.read(body(mvc.perform(staff(post("/admin/api/v1/document-types")).content(json(Map.of("name", Map.of("en", "Business licence",
				"am", "የንግድ ፈቃድ"))))).andExpect(status().isCreated())), "$.id");
		mvc.perform(staff(post("/admin/api/v1/document-types")).content(json(Map.of("name", Map.of("am", "x"))))).andExpect(status().isBadRequest());
		String slot = JsonPath.read(body(mvc.perform(staff(post("/admin/api/v1/partners/{id}/documents/requests", pid))
				.content(json(Map.of("documentTypeId", type, "note", "the current one")))).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("REQUESTED")).andExpect(jsonPath("$.title").value("Business licence"))), "$.id");
		byte[] pdf = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n".getBytes();
		mvc.perform(multipart("/admin/api/v1/partners/{id}/documents", pid).file(new MockMultipartFile("file", "x.exe", "application/pdf", "MZ...".getBytes()))
				.param("title", "bad").header("X-Gateway-Secret", "gw-secret").header("X-Staff-Id", staffId.toString()).header("X-Staff-Role", "ADMIN"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.file").exists());
		String staffDoc = JsonPath.read(body(mvc.perform(multipart("/admin/api/v1/partners/{id}/documents", pid)
				.file(new MockMultipartFile("file", "tin.pdf", "application/pdf", pdf)).param("title", "TIN certificate")
				.header("X-Gateway-Secret", "gw-secret").header("X-Staff-Id", staffId.toString()).header("X-Staff-Role", "ADMIN"))
			.andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("UPLOADED")).andExpect(jsonPath("$.uploadedBy").value("STAFF"))), "$.id");

		Map<String, Object> viewer = addMember(owner, ((List<String>) owner.get("apps")).get(0), "VIEWER");
		mvc.perform(multipart("/partner/api/v1/documents").file(new MockMultipartFile("file", "lic.pdf", "application/pdf", pdf)).param("requestId", slot)
				.header("X-Gateway-Secret", "gw-secret").header("X-Partner-User-Id", viewer.get("memberId").toString()).header("X-Partner-Id", pid))
			.andExpect(status().isForbidden());
		mvc.perform(multipart("/partner/api/v1/documents").file(new MockMultipartFile("file", "lic.pdf", "application/pdf", pdf)).param("requestId", slot)
				.header("X-Gateway-Secret", "gw-secret").header("X-Partner-User-Id", owner.get("memberId").toString()).header("X-Partner-Id", pid))
			.andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("UPLOADED")).andExpect(jsonPath("$.uploadedBy").value("PARTNER"))
			.andExpect(jsonPath("$.contentType").value("application/pdf"));
		mvc.perform(portal(get("/partner/api/v1/documents"), viewer)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
		mvc.perform(staff(post("/admin/api/v1/partners/{id}/documents/{d}/review", pid, slot)).content(json(Map.of("status", "REJECTED"))))
			.andExpect(status().isBadRequest());
		mvc.perform(staff(post("/admin/api/v1/partners/{id}/documents/{d}/review", pid, slot)).content(json(Map.of("status", "APPROVED", "note", "fine"))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.reviewedBy").value(staffId.toString()));
		mvc.perform(staff(get("/admin/api/v1/partners/{id}/documents/{d}/download", pid, staffDoc), "VIEWER")).andExpect(status().isFound())
			.andExpect(header().string("Location", org.hamcrest.Matchers.containsString("ttl=300")));
		mvc.perform(portal(get("/partner/api/v1/documents/{d}/download", slot), viewer)).andExpect(status().isFound());
		mvc.perform(portal(get("/partner/api/v1/documents/{d}/download", slot), viewer).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
			.andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.startsWith("http://storage.test/"))).andExpect(jsonPath("$.fileName").value("lic.pdf"))
			.andExpect(jsonPath("$.expiresAt").exists());
		Map<String, Object> other = partner(0);
		mvc.perform(portal(get("/partner/api/v1/documents/{d}/download", slot), other)).andExpect(status().isNotFound());
		mvc.perform(staff(get("/admin/api/v1/partners/{id}", pid))).andExpect(jsonPath("$.documents.approved").value(1)).andExpect(jsonPath("$.documents.uploaded").value(1));
	}

	@Test
	void ownerChange() throws Exception {
		Map<String, Object> owner = partner(1);
		String pid = (String) owner.get("partnerId");
		Map<String, Object> dev = addMember(owner, ((List<String>) owner.get("apps")).get(0), "DEVELOPER");
		String devEmail = jdbc.sql("SELECT email FROM partner_member WHERE id = :id").param("id", UUID.fromString((String) dev.get("memberId"))).query(String.class).single();
		mvc.perform(staff(post("/admin/api/v1/partners/{id}/owner", pid)).content(json(Map.of("name", "New Owner", "email", devEmail))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.owner.memberId").value(dev.get("memberId")));
		mvc.perform(portal(get("/partner/api/v1/me"), owner)).andExpect(status().isUnauthorized());
		mvc.perform(portal(get("/partner/api/v1/me"), dev)).andExpect(jsonPath("$.member.role").value("OWNER"));
		mvc.perform(staff(post("/admin/api/v1/partners/{id}/owner", pid)).content(json(Map.of("name", "Third", "email", "third@example.com"))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.owner.email").value("third@example.com"));
		verify(mailer, atLeastOnce()).invite(eq("third@example.com"), anyString(), anyString(), eq(true));
		verify(mailer, never()).invite(eq(devEmail), anyString(), anyString(), eq(true));
	}

	@Test
	void readModelsComeFromTheOwningServices() throws Exception {
		Map<String, Object> owner = partner(1);
		UUID app = UUID.fromString(((List<String>) owner.get("apps")).get(0));
		when(registry.config(app)).thenReturn(Map.of(
				"detail", Map.of("app", Map.of("id", app.toString(), "slug", "sr", "status", "LIVE", "name", Map.of("en", "Selam", "am", "ሰላም"),
						"categories", List.of("travel"), "entryUrl", "https://sr.example.com"),
						"capabilities", List.of(Map.of("capability", "notify.sms", "state", "GRANTED", "purpose", Map.of())),
						"environments", List.of(Map.of("environment", "DEV", "allowedCidrs", List.of("203.0.113.10/32"), "callbackUrl", "https://cb.example.com")),
						"notificationLimits", List.of(Map.of("channel", "SMS", "maxPerDay", 100)), "keys", List.of()),
				"catalog", List.of(Map.of("key", "notify.sms", "label", "SMS", "group", "Notifications", "sensitive", false),
						Map.of("key", "user.full_name", "label", "Your name", "group", "Your details", "sensitive", true))));
		mvc.perform(portal(get("/partner/api/v1/apps/{a}", app), owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.listing.category").value("travel")).andExpect(jsonPath("$.listing.languages.length()").value(2))
			.andExpect(jsonPath("$.allowedIps[0]").value("203.0.113.10/32")).andExpect(jsonPath("$.callbackUrl").value("https://cb.example.com"))
			.andExpect(jsonPath("$.role").value("OWNER"));
		mvc.perform(portal(get("/partner/api/v1/apps/{a}/capabilities", app), owner))
			.andExpect(jsonPath("$[0].state").value("GRANTED")).andExpect(jsonPath("$[1].state").value("NOT_GRANTED"));
		when(registry.reports(eq(app), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(
				Map.of("id", "00000000-0000-0000-0000-000000000002", "kind", "APP", "reason", "SPAM", "status", "OPEN", "createdAt", "2026-10-02T00:00:00Z"),
				Map.of("id", "00000000-0000-0000-0000-000000000001", "kind", "APP", "reason", "SCAM", "status", "OPEN", "createdAt", "2026-10-01T00:00:00Z")));
		when(users.activityReports(eq(app), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(
				Map.of("id", "00000000-0000-0000-0000-000000000003", "kind", "ACTIVITY_CARD", "reason", "SPAM", "status", "OPEN", "createdAt", "2026-10-01T12:00:00Z")));
		String page = body(mvc.perform(portal(get("/partner/api/v1/apps/{a}/reports?limit=2", app), owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].reason").value("SPAM")).andExpect(jsonPath("$.items[1].kind").value("ACTIVITY_CARD"))
			.andExpect(jsonPath("$.nextCursor").exists()));
		assertThat(page).doesNotContain("userId");
		mvc.perform(portal(get("/partner/api/v1/apps/{a}/users/stats", UUID.randomUUID()), owner)).andExpect(status().isNotFound());
		mvc.perform(portal(get("/partner/api/v1/apps/{a}/users?cursor=garbage", app), owner)).andExpect(status().isBadRequest());
	}

	@Test
	void onlyThroughTheGateway() throws Exception {
		mvc.perform(get("/admin/api/v1/partners")).andExpect(status().isUnauthorized());
		mvc.perform(get("/admin/api/v1/partners").header("X-Gateway-Secret", "gw-secret").header("X-Staff-Id", "x").header("X-Staff-Role", "ADMIN"))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/partner/api/v1/me").header("X-Gateway-Secret", "gw-secret")).andExpect(status().isUnauthorized());
		mvc.perform(get("/partner/api/v1/me").header("X-Partner-User-Id", UUID.randomUUID().toString()).header("X-Partner-Id", UUID.randomUUID().toString()))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/partner/api/v1/me").header("X-Gateway-Secret", "gw-secret").header("X-Partner-User-Id", UUID.randomUUID().toString())
			.header("X-Partner-Id", UUID.randomUUID().toString())).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("not_partner"));
		mvc.perform(get("/internal/partner-access/{m}", UUID.randomUUID()).header("X-Internal-Secret", "int-secret")).andExpect(status().isNotFound());
	}

}
