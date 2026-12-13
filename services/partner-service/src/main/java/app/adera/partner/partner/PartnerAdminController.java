package app.adera.partner.partner;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.StaffActor;
import app.adera.partner.auth.StaffRole;
import app.adera.partner.common.ClientIp;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Backoffice: partners. Any staff role reads; ADMIN and above change. Every change is audited. */
@RestController
@RequestMapping("/admin/api/v1/partners")
public class PartnerAdminController {

	private final PartnerService service;
	private final PartnerViews views;
	public PartnerAdminController(PartnerService service, PartnerViews views) {
		this.service = service;
		this.views = views;
	}

	static StaffActor writer(UUID id, StaffRole role, HttpServletRequest request) {
		role.require(StaffRole.ADMIN);
		return new StaffActor(id, role, ClientIp.of(request));
	}

	@GetMapping
	public Map<String, Object> list(@RequestParam(required = false) String status, @RequestParam(required = false) String kycStatus,
			@RequestParam(required = false) String appId, @RequestParam(required = false) String q, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "50") int limit) {
		PartnerService.Page page = service.list(status, kycStatus, appId, q, cursor, limit);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", views.list(page.items()));
		out.put("nextCursor", page.nextCursor());
		return out;
	}

	@PostMapping
	public ResponseEntity<Map<String, Object>> create(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		Partner p = service.create(body, writer(staffId, role, request));
		return ResponseEntity.status(HttpStatus.CREATED).body(views.detail(p));
	}

	@GetMapping("/{id}")
	public Map<String, Object> detail(@PathVariable UUID id) {
		return views.detail(service.get(id));
	}

	@PatchMapping("/{id}")
	public Map<String, Object> update(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		return views.detail(service.update(id, body, writer(staffId, role, request)));
	}

	@PostMapping("/{id}/suspend")
	public Map<String, Object> suspend(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return views.detail(service.setSuspended(id, true, body == null ? Map.of() : body, writer(staffId, role, request)));
	}

	@PostMapping("/{id}/unsuspend")
	public Map<String, Object> unsuspend(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return views.detail(service.setSuspended(id, false, body == null ? Map.of() : body, writer(staffId, role, request)));
	}

	@PutMapping("/{id}/kyc")
	public Map<String, Object> kyc(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		return views.detail(service.setKyc(id, body, writer(staffId, role, request)));
	}

	@PostMapping("/{id}/owner")
	public Map<String, Object> owner(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		return views.detail(service.changeOwner(id, body, writer(staffId, role, request)));
	}

	@PostMapping("/{id}/owner/resend-invite")
	public Map<String, Object> resendInvite(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			HttpServletRequest request) {
		return views.detail(service.resendOwnerInvite(id, writer(staffId, role, request)));
	}

	@PutMapping("/{id}/apps/{appId}")
	public Map<String, Object> linkApp(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@PathVariable UUID appId, HttpServletRequest request) {
		return views.detail(service.linkApp(id, appId, writer(staffId, role, request)));
	}

	@DeleteMapping("/{id}/apps/{appId}")
	public Map<String, Object> unlinkApp(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@PathVariable UUID appId, HttpServletRequest request) {
		return views.detail(service.unlinkApp(id, appId, writer(staffId, role, request)));
	}

	/** The partner's active team (owner first) with their per-app roles. */
	@GetMapping("/{id}/members")
	@SuppressWarnings("unchecked")
	public List<Map<String, Object>> members(@PathVariable UUID id) {
		return (List<Map<String, Object>>) views.detail(service.get(id)).get("members");
	}

}
