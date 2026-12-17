package app.adera.payment.payout;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.clients.AuditClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Fields;
import app.adera.payment.config.PaymentProperties;
import app.adera.payment.ledger.HoldReleaseService;
import app.adera.payment.ledger.LedgerService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Backoffice money pages. VIEWER reads everything; ADMIN decides withdrawals and payout accounts; all decisions are audited. */
@RestController
@RequestMapping("/admin/api/v1")
public class StaffMoneyController {

	private final MoneyQueries queries;
	private final WithdrawalService withdrawals;
	private final PayoutAccountService accounts;
	private final HoldReleaseService releases;
	private final LedgerService ledger;
	private final AuditClient audit;
	private final TransactionTemplate tx;
	private final PaymentProperties props;
	private final AutoPayoutService autoPayouts;

	public StaffMoneyController(MoneyQueries queries, WithdrawalService withdrawals, PayoutAccountService accounts, HoldReleaseService releases,
			LedgerService ledger, AuditClient audit, TransactionTemplate tx, PaymentProperties props, AutoPayoutService autoPayouts) {
		this.autoPayouts = autoPayouts;
		this.queries = queries;
		this.withdrawals = withdrawals;
		this.accounts = accounts;
		this.releases = releases;
		this.ledger = ledger;
		this.audit = audit;
		this.tx = tx;
		this.props = props;
	}

	@GetMapping("/money/overview")
	public Map<String, Object> overview() {
		releases.releaseDue(null);
		return queries.overview();
	}

	/** Is the ledger consistent? Every journal balances and every cached balance equals its entries. */
	@GetMapping("/money/ledger-check")
	public Map<String, Object> ledgerCheck() {
		List<String> problems = ledger.check();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("ok", problems.isEmpty());
		out.put("problems", problems);
		return out;
	}

	@GetMapping("/payments")
	public Map<String, Object> payments(@RequestParam(required = false) UUID appId, @RequestParam(required = false) String currency,
			@RequestParam(required = false) String status, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
			@RequestParam(required = false) String q, @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int limit) {
		MoneyQueries.TxPage page = queries.transactions(MoneyQueries.filter(null, appId, currency, status, from, to, q), cursor, limit, true);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", page.items());
		out.put("nextCursor", page.nextCursor());
		return out;
	}

	@GetMapping("/payments/{paymentId}")
	public Map<String, Object> payment(@PathVariable UUID paymentId) {
		return queries.transaction(paymentId, null, true);
	}

	/** Dev stack only (ADERA_ENV=dev), SUPER_ADMIN: end a payment's holding period now (e2e tests and demos). */
	@PostMapping("/payments/{paymentId}/release-now")
	public Map<String, Object> releaseNow(@RequestHeader("X-Staff-Id") UUID id, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID paymentId,
			HttpServletRequest request) {
		if (!props.isDev()) {
			throw new ApiException(403, "dev_only");
		}
		role.require(StaffRole.SUPER_ADMIN);
		StaffActor actor = StaffActor.of(id, role, request);
		Boolean released = tx.execute(s -> {
			boolean done = releases.release(paymentId, true);
			if (done) {
				audit.record(actor.id().toString(), actor.role().name(), "payment.release_now", "payment", paymentId.toString(), Map.of(), actor.ip());
			}
			return done;
		});
		if (!Boolean.TRUE.equals(released)) {
			throw new ApiException(409, "not_pending");
		}
		return queries.transaction(paymentId, null, true);
	}

	// ---- withdrawals -----------------------------------------------------------------------------------------------------

	/** Manual withdrawals and automatic payouts; {@code kind} MANUAL | AUTO narrows it. */
	@GetMapping("/withdrawals")
	public Map<String, Object> withdrawals(@RequestParam(required = false) String status, @RequestParam(required = false) String currency,
			@RequestParam(required = false) UUID partnerId, @RequestParam(required = false) UUID appId, @RequestParam(required = false) String kind,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int limit) {
		String cur = null;
		if (currency != null && !currency.isBlank()) {
			cur = Fields.currency(currency);
			if (cur == null) {
				throw ApiException.validation("currency", "USD or ETB");
			}
		}
		WithdrawalService.Page page = withdrawals.listForStaff(status == null || status.isBlank() ? null : status.toUpperCase(),
				kind == null || kind.isBlank() ? null : kind.toUpperCase(), cur, partnerId, appId, cursor, limit);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", page.items().stream().map(w -> withdrawals.view(w, true)).toList());
		out.put("nextCursor", page.nextCursor());
		return out;
	}

	@GetMapping("/withdrawals/{id}")
	public Map<String, Object> withdrawal(@PathVariable UUID id) {
		return withdrawals.view(withdrawals.find(id).orElseThrow(ApiException::notFound), true);
	}

	@PostMapping("/withdrawals/{id}/approve")
	public Map<String, Object> approve(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return withdrawals.view(withdrawals.approve(id, body == null ? Map.of() : body, StaffActor.of(staffId, role, request)), true);
	}

	@PostMapping("/withdrawals/{id}/reject")
	public Map<String, Object> reject(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return withdrawals.view(withdrawals.reject(id, body == null ? Map.of() : body, StaffActor.of(staffId, role, request)), true);
	}

	/** A FAILED automatic payout: send it again now (ADMIN, audited). */
	@PostMapping("/withdrawals/{id}/retry")
	public Map<String, Object> retry(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			HttpServletRequest request) {
		return withdrawals.view(autoPayouts.retryNow(id, StaffActor.of(staffId, role, request)), true);
	}

	@PostMapping("/withdrawals/{id}/mark-paid")
	public Map<String, Object> markPaid(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return withdrawals.view(withdrawals.markPaid(id, body == null ? Map.of() : body, StaffActor.of(staffId, role, request)), true);
	}

	// ---- payout accounts -------------------------------------------------------------------------------------------------

	@GetMapping("/payout-accounts")
	public Map<String, Object> payoutAccounts(@RequestParam(required = false) String status, @RequestParam(required = false) UUID partnerId) {
		return Map.of("items", accounts.listForStaff(status == null || status.isBlank() ? null : status.toUpperCase(), partnerId).stream()
			.map(accounts::staffView).toList());
	}

	@GetMapping("/payout-accounts/{id}")
	public Map<String, Object> payoutAccount(@PathVariable UUID id) {
		return accounts.staffView(accounts.find(id).orElseThrow(ApiException::notFound));
	}

	@PostMapping("/payout-accounts/{id}/approve")
	public Map<String, Object> approveAccount(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@PathVariable UUID id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return accounts.staffView(accounts.approve(id, body == null ? Map.of() : body, StaffActor.of(staffId, role, request)));
	}

	@PostMapping("/payout-accounts/{id}/reject")
	public Map<String, Object> rejectAccount(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@PathVariable UUID id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
		return accounts.staffView(accounts.reject(id, body == null ? Map.of() : body, StaffActor.of(staffId, role, request)));
	}

}
