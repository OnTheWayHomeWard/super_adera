package app.adera.partner.request;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.StaffActor;
import app.adera.partner.auth.StaffRole;
import app.adera.partner.common.ClientIp;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Backoffice: partners' change requests. Any staff role reads; ADMIN and above approve, decline and write. */
@RestController
@RequestMapping("/admin/api/v1/partner-requests")
public class RequestAdminController {

	private final ChangeRequestService service;

	public RequestAdminController(ChangeRequestService service) {
		this.service = service;
	}

	private static StaffActor writer(UUID id, StaffRole role, HttpServletRequest request) {
		role.require(StaffRole.ADMIN);
		return new StaffActor(id, role, ClientIp.of(request));
	}

	/** status: PENDING (default), APPROVED, DECLINED, CANCELLED or ANY. */
	@GetMapping
	public Map<String, Object> list(@RequestParam(required = false) String status, @RequestParam(required = false) String type,
			@RequestParam(required = false) String partnerId, @RequestParam(required = false) String appId, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "50") int limit) {
		ChangeRequestService.Page page = service.listForStaff(status, type, partnerId, appId, cursor, limit);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", page.items());
		out.put("nextCursor", page.nextCursor());
		return out;
	}

	@GetMapping("/{id}")
	public Map<String, Object> get(@PathVariable UUID id) {
		return service.getForStaff(id);
	}

	@PostMapping("/{id}/approve")
	public Map<String, Object> approve(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return service.approve(id, body == null ? Map.of() : body, writer(staffId, role, request));
	}

	@PostMapping("/{id}/decline")
	public Map<String, Object> decline(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return service.decline(id, body == null ? Map.of() : body, writer(staffId, role, request));
	}

	@PostMapping("/{id}/messages")
	public Map<String, Object> message(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		return service.staffMessage(id, body, writer(staffId, role, request));
	}

}
