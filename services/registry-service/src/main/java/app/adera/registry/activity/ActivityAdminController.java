package app.adera.registry.activity;

import java.util.Map;
import java.util.UUID;

import app.adera.registry.audit.Actor;
import app.adera.registry.auth.Role;
import app.adera.registry.common.ClientIp;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff API for Activities (docs section 17). Any staff role reads; ADMIN changes an app's settings and its kill switch; only
 * SUPER_ADMIN may switch activities off (or on again) for every app at once. Every change is audited.
 */
@RestController
@RequestMapping("/admin/api/v1")
public class ActivityAdminController {

	private final ActivitySettingsService service;

	public ActivityAdminController(ActivitySettingsService service) {
		this.service = service;
	}

	private static Actor actor(UUID id, Role role, HttpServletRequest request) {
		return new Actor(id, role, ClientIp.of(request));
	}

	@GetMapping("/apps/{appId}/activity-settings")
	public ActivitySettingsRepository.Settings get(@PathVariable UUID appId) {
		return service.get(appId);
	}

	@PutMapping("/apps/{appId}/activity-settings")
	public ActivitySettingsRepository.Settings set(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") Role role,
			@PathVariable UUID appId, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		role.require(Role.ADMIN);
		return service.set(appId, body, actor(id, role, request));
	}

	@PostMapping("/apps/{appId}/activities/kill")
	public ActivitySettingsRepository.Settings kill(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") Role role,
			@PathVariable UUID appId, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		role.require(Role.ADMIN);
		return service.kill(appId, body == null ? Map.of() : body, actor(id, role, request));
	}

	@PostMapping("/apps/{appId}/activities/unkill")
	public ActivitySettingsRepository.Settings unkill(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") Role role,
			@PathVariable UUID appId, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		role.require(Role.ADMIN);
		return service.unkill(appId, body == null ? Map.of() : body, actor(id, role, request));
	}

	@GetMapping("/activity-settings/global")
	public ActivitySettingsRepository.Global global() {
		return service.global();
	}

	@PutMapping("/activity-settings/global")
	public ActivitySettingsRepository.Global setGlobal(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") Role role,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		role.require(Role.SUPER_ADMIN);
		return service.setGlobal(body, actor(id, role, request));
	}

}
