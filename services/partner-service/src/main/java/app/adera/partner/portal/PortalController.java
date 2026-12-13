package app.adera.partner.portal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import app.adera.partner.auth.KratosClient;
import app.adera.partner.client.RegistryClient;
import app.adera.partner.common.ApiException;
import app.adera.partner.common.ClientIp;
import app.adera.partner.common.Cursor;
import app.adera.partner.document.DocumentService;
import app.adera.partner.member.Access;
import app.adera.partner.member.Member;
import app.adera.partner.member.MemberAuditRepository;
import app.adera.partner.member.TeamService;
import app.adera.partner.partner.CompanyRules;
import app.adera.partner.partner.Partner;
import app.adera.partner.partner.PartnerRepository;
import app.adera.partner.partner.PartnerViews;
import app.adera.partner.request.ChangeRequestService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * The partner portal API ({@code /partner/api/v1}, behind the gateway's partner forward-auth). Roles are enforced here (the portal only
 * hides what a role cannot do): reading an app needs any role in it; change requests need OWNER, MANAGER or DEVELOPER; team, company
 * and KYC uploads need the OWNER. Someone else's app answers 404.
 */
@RestController
@RequestMapping("/partner/api/v1")
public class PortalController {

	private final AppReadService apps;
	private final RegistryClient registry;
	private final ChangeRequestService requests;
	private final TeamService team;
	private final DocumentService documents;
	private final PartnerRepository partners;
	private final PartnerViews views;
	private final MemberAuditRepository memberAudit;
	private final KratosClient kratos;
	private final TransactionTemplate tx;

	public PortalController(AppReadService apps, RegistryClient registry, ChangeRequestService requests, TeamService team, DocumentService documents,
			PartnerRepository partners, PartnerViews views, MemberAuditRepository memberAudit, KratosClient kratos,
			org.springframework.transaction.PlatformTransactionManager txManager) {
		this.apps = apps;
		this.registry = registry;
		this.requests = requests;
		this.team = team;
		this.documents = documents;
		this.partners = partners;
		this.views = views;
		this.memberAudit = memberAudit;
		this.kratos = kratos;
		this.tx = new TransactionTemplate(txManager);
	}

	private static Map<String, Object> page(List<Map<String, Object>> items, String next) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", items);
		out.put("nextCursor", next);
		return out;
	}

	// ---- who am I ----

	@GetMapping("/me")
	public Map<String, Object> me(Access access) {
		Member m = access.member();
		Map<String, Object> member = new LinkedHashMap<>();
		member.put("id", m.id());
		member.put("name", m.name());
		member.put("email", m.email());
		member.put("phone", m.phone());
		member.put("title", m.title());
		member.put("role", m.owner() ? "OWNER" : "MEMBER");
		Partner p = access.partner();
		Map<String, Object> partner = new LinkedHashMap<>();
		partner.put("id", p.id());
		partner.put("company", PartnerViews.company(p.company()));
		partner.put("status", p.status());
		partner.put("kycStatus", p.kycStatus());
		Map<UUID, Map<String, Object>> info = views.appInfo(new ArrayList<>(access.apps().keySet()));
		List<Map<String, Object>> appList = new ArrayList<>();
		Map<String, Object> abilities = new LinkedHashMap<>();
		access.apps().forEach((appId, role) -> {
			Map<String, Object> i = info.get(appId);
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("appId", appId);
			row.put("slug", i.get("slug"));
			row.put("name", i.get("name"));
			row.put("logoUrl", i.get("logoUrl"));
			row.put("status", i.get("status"));
			row.put("role", role.name());
			appList.add(row);
			abilities.put(appId.toString(), role.abilities());
		});
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("member", member);
		out.put("partner", partner);
		out.put("apps", appList);
		out.put("abilities", abilities);
		return out;
	}

	// ---- one app (any role in it) ----

	@GetMapping("/apps/{appId}")
	public Map<String, Object> app(Access access, @PathVariable UUID appId) {
		AppRole role = access.require(appId, AppRole.CONFIG_READ);
		return apps.config(appId, role);
	}

	@GetMapping("/apps/{appId}/capabilities")
	public List<Map<String, Object>> capabilities(Access access, @PathVariable UUID appId) {
		access.require(appId, AppRole.CONFIG_READ);
		return apps.capabilities(appId);
	}

	@GetMapping("/apps/{appId}/users/stats")
	public Map<String, Object> userStats(Access access, @PathVariable UUID appId) {
		access.require(appId, AppRole.CONFIG_READ);
		return apps.userStats(appId);
	}

	@GetMapping("/apps/{appId}/users")
	public Map<String, Object> users(Access access, @PathVariable UUID appId, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "50") int limit) {
		access.require(appId, AppRole.CONFIG_READ);
		AppReadService.Page p = apps.users(appId, cursor, limit);
		return page(p.items(), p.nextCursor());
	}

	@GetMapping("/apps/{appId}/reviews")
	public Map<String, Object> reviews(Access access, @PathVariable UUID appId, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "50") int limit) {
		access.require(appId, AppRole.CONFIG_READ);
		return apps.reviews(appId, cursor, limit);
	}

	@GetMapping("/apps/{appId}/reports")
	public Map<String, Object> reports(Access access, @PathVariable UUID appId, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "50") int limit) {
		access.require(appId, AppRole.CONFIG_READ);
		AppReadService.Page p = apps.reports(appId, cursor, limit);
		return page(p.items(), p.nextCursor());
	}

	// ---- change requests ----

	@GetMapping("/requests")
	public Map<String, Object> requests(Access access, @RequestParam(required = false) String appId, @RequestParam(required = false) String status,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int limit) {
		ChangeRequestService.Page p = requests.listForPartner(access, appId, status, cursor, limit);
		return page(p.items(), p.nextCursor());
	}

	@PostMapping("/requests")
	public ResponseEntity<Map<String, Object>> createRequest(Access access, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(requests.create(access, body, ClientIp.of(request)));
	}

	@GetMapping("/requests/{id}")
	public Map<String, Object> request(Access access, @PathVariable UUID id) {
		return requests.getForPartner(access, id);
	}

	@PostMapping("/requests/{id}/cancel")
	public Map<String, Object> cancel(Access access, @PathVariable UUID id, HttpServletRequest request) {
		return requests.cancel(access, id, ClientIp.of(request));
	}

	@PostMapping("/requests/{id}/messages")
	public Map<String, Object> message(Access access, @PathVariable UUID id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return requests.partnerMessage(access, id, body, ClientIp.of(request));
	}

	// ---- team (owner only) ----

	private Map<String, Object> teamView(Member m) {
		Map<String, Object> row = PartnerViews.person(m);
		row.put("role", m.owner() ? "OWNER" : "MEMBER");
		List<Map<String, Object>> access = new ArrayList<>();
		team.accessOf(m).forEach((app, role) -> access.add(Map.of("appId", app, "role", role.name())));
		row.put("access", access);
		row.put("createdAt", m.createdAt());
		return row;
	}

	@GetMapping("/team")
	public List<Map<String, Object>> team(Access access) {
		return team.list(access).stream().map(this::teamView).toList();
	}

	@PostMapping("/team")
	public ResponseEntity<Map<String, Object>> addMember(Access access, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(teamView(team.add(access, body, ClientIp.of(request))));
	}

	@PatchMapping("/team/{memberId}")
	public Map<String, Object> updateMember(Access access, @PathVariable UUID memberId, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return teamView(team.update(access, memberId, body, ClientIp.of(request)));
	}

	@DeleteMapping("/team/{memberId}")
	public ResponseEntity<Void> removeMember(Access access, @PathVariable UUID memberId, HttpServletRequest request) {
		team.remove(access, memberId, ClientIp.of(request));
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/team/{memberId}/resend-invite")
	public Map<String, Object> resendInvite(Access access, @PathVariable UUID memberId, HttpServletRequest request) {
		team.resendInvite(access, memberId, ClientIp.of(request));
		return Map.of("status", "sent");
	}

	// ---- company and KYC ----

	private Map<String, Object> companyView(Partner p) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", p.id());
		out.put("company", PartnerViews.company(p.company()));
		out.put("status", p.status());
		out.put("kycStatus", p.kycStatus());
		out.put("kycNote", p.kycNote());
		out.put("editableFields", CompanyRules.OWNER_FIELDS.stream().sorted().toList());
		return out;
	}

	@GetMapping("/company")
	public Map<String, Object> company(Access access) {
		return companyView(access.partner());
	}

	/** The owner changes the contact details only (email, phone, address, website); names and numbers are changed by Adera. */
	@PatchMapping("/company")
	public Map<String, Object> updateCompany(Access access, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		access.requireOwner();
		UUID id = access.partner().id();
		tx.executeWithoutResult(s -> {
			Partner p = partners.lock(id).orElseThrow(ApiException::notFound);
			partners.updateCompany(id, CompanyRules.merge(p.company(), body, CompanyRules.OWNER_FIELDS), java.time.Instant.now());
			memberAudit.record(access.member(), "company.update", "partner", id.toString(), Map.of("fields", List.copyOf(body.keySet())), ClientIp.of(request));
		});
		return companyView(partners.find(id).orElseThrow());
	}

	@GetMapping("/documents")
	public List<Map<String, Object>> documents(Access access) {
		return documents.list(access.partner().id(), false);
	}

	@PostMapping("/documents")
	public ResponseEntity<Map<String, Object>> upload(Access access, @RequestPart(name = "file", required = false) MultipartFile file,
			@RequestParam(required = false) String title, @RequestParam(required = false) String requestId, HttpServletRequest request) {
		UUID slot = null;
		if (requestId != null && !requestId.isBlank()) {
			try {
				slot = UUID.fromString(requestId.trim());
			}
			catch (IllegalArgumentException e) {
				throw ApiException.validation("requestId", "must be the id of a requested document");
			}
		}
		return ResponseEntity.status(HttpStatus.CREATED).body(documents.partnerUpload(access, file, title, slot, ClientIp.of(request)));
	}

	/** 302 to a 5-minute link; with {@code Accept: application/json}: 200 {url, fileName, expiresAt}. */
	@GetMapping("/documents/{id}/download")
	public ResponseEntity<?> download(Access access, @PathVariable UUID id,
			@org.springframework.web.bind.annotation.RequestHeader(value = "Accept", required = false) String accept) {
		return app.adera.partner.document.DocumentAdminController.linkOrRedirect(documents.download(access.partner().id(), id), accept);
	}

	// ---- security ----

	@GetMapping("/me/sessions")
	public List<KratosClient.SessionInfo> sessions(Access access) {
		return kratos.sessions(access.member().identityId());
	}

	@DeleteMapping("/me/sessions/{sessionId}")
	public ResponseEntity<Void> revokeSession(Access access, @PathVariable UUID sessionId, HttpServletRequest request) {
		boolean mine = kratos.sessions(access.member().identityId()).stream().anyMatch(s -> s.id().equals(sessionId));
		if (!mine) {
			throw ApiException.notFound();
		}
		kratos.revokeSession(sessionId);
		tx.executeWithoutResult(s -> memberAudit.record(access.member(), "session.revoke", "session", sessionId.toString(), Map.of(), ClientIp.of(request)));
		return ResponseEntity.noContent().build();
	}

	// ---- the team's activity (owner) ----

	@GetMapping("/audit")
	public Map<String, Object> audit(Access access, @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int limit) {
		access.requireOwner();
		int size = Math.max(1, Math.min(limit, 100));
		List<Map<String, Object>> rows = memberAudit.list(access.partner().id(), Cursor.parse(cursor), size + 1);
		String next = null;
		if (rows.size() > size) {
			rows = rows.subList(0, size);
			Map<String, Object> last = rows.get(size - 1);
			next = new Cursor((java.time.Instant) last.get("at"), String.valueOf(last.get("id"))).encode();
		}
		return page(rows, next);
	}

}
