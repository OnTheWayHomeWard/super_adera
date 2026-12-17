package app.adera.payment.payout;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.ledger.HoldReleaseService;
import app.adera.payment.settings.AppFeeService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Backoffice: one mini app's money (fees, balances, counts) and its own fee. VIEWER reads; ADMIN sets or clears the app's fee
 * (audited as payment_fee.app_set / payment_fee.app_clear). The app's payments and withdrawals are the staff lists with ?appId=.
 */
@RestController
@RequestMapping("/admin/api/v1/money")
public class AppMoneyController {

	private final AppFeeService fees;
	private final MoneyQueries queries;
	private final HoldReleaseService releases;

	public AppMoneyController(AppFeeService fees, MoneyQueries queries, HoldReleaseService releases) {
		this.fees = fees;
		this.queries = queries;
		this.releases = releases;
	}

	@GetMapping("/apps/{appId}")
	public Map<String, Object> app(@PathVariable UUID appId) {
		releases.releaseDue(List.of(appId));
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("appId", appId);
		out.put("fees", fees.view(appId));
		out.put("balances", queries.appBalances(appId));
		out.put("counts", queries.appCounts(appId));
		return out;
	}

	/** MERGE the app's own fees: {"feeBps": {"USD": {"card": 450}}}. Answers like GET. */
	@PutMapping("/apps/{appId}/fees")
	public Map<String, Object> setFees(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID appId,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		fees.set(appId, body, StaffActor.of(id, role, request));
		return app(appId);
	}

	/** The app goes back to the general fee for this currency and method. Answers like GET (also when it had no own fee). */
	@DeleteMapping("/apps/{appId}/fees/{currency}/{method}")
	public Map<String, Object> clearFee(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID appId,
			@PathVariable String currency, @PathVariable String method, HttpServletRequest request) {
		fees.clear(appId, currency, method, StaffActor.of(id, role, request));
		return app(appId);
	}

	/** Every app that has its own fee: one item per (app, currency, method). */
	@GetMapping("/app-fees")
	public Map<String, Object> appFees() {
		return Map.of("items", fees.all());
	}

}
