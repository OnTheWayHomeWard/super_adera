package app.adera.payment.settings;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Backoffice: money settings and the bank list. VIEWER reads; ADMIN writes; the global kill switch needs SUPER_ADMIN. */
@RestController
@RequestMapping("/admin/api/v1")
public class SettingsAdminController {

	private final SettingsService settings;
	private final BankService banks;

	public SettingsAdminController(SettingsService settings, BankService banks) {
		this.settings = settings;
		this.banks = banks;
	}

	@GetMapping("/payment-settings")
	public Map<String, Object> get() {
		return SettingsService.view(settings.get());
	}

	@PutMapping("/payment-settings")
	public Map<String, Object> put(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") StaffRole role, @RequestBody Map<String, Object> body,
			HttpServletRequest request) {
		return SettingsService.view(settings.update(body, StaffActor.of(id, role, request)));
	}

	@GetMapping("/banks")
	public List<Map<String, Object>> banks() {
		return banks.list(false).stream().map(BankService::view).toList();
	}

	@PostMapping("/banks")
	@ResponseStatus(HttpStatus.CREATED)
	public Map<String, Object> create(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") StaffRole role, @RequestBody Map<String, Object> body,
			HttpServletRequest request) {
		return BankService.view(banks.create(body, StaffActor.of(id, role, request)));
	}

	@GetMapping("/banks/{bankId}")
	public Map<String, Object> bank(@PathVariable UUID bankId) {
		return BankService.view(banks.find(bankId).orElseThrow(ApiException::notFound));
	}

	@PatchMapping("/banks/{bankId}")
	public Map<String, Object> update(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID bankId,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		return BankService.view(banks.update(bankId, body, StaffActor.of(id, role, request)));
	}

}
