package app.adera.payment.payout;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.payment.auth.PartnerAuthorizer;
import app.adera.payment.auth.PartnerMember;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Csv;
import app.adera.payment.common.Fields;
import app.adera.payment.ledger.HoldReleaseService;
import app.adera.payment.settings.AppFeeService;
import app.adera.payment.settings.BankService;
import app.adera.payment.settings.PaymentSettings;
import app.adera.payment.settings.SettingsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The partner portal's money pages ({@code /partner/api/v1/money/*}, routed here by the gateway after partner forward-auth).
 * Every call asks partner-service (cached 30 s) what this member may do; the role table is enforced in {@link PartnerMember}.
 * Before balances are shown, the apps' payments whose holding period is over are released.
 */
@RestController
@RequestMapping("/partner/api/v1/money")
public class PartnerMoneyController {

	private static final int CSV_MAX_ROWS = 10_000;

	private final PartnerAuthorizer auth;
	private final MoneyQueries queries;
	private final HoldReleaseService releases;
	private final SettingsService settings;
	private final BankService banks;
	private final PayoutAccountService accounts;
	private final WithdrawalService withdrawals;
	private final AppFeeService appFees;

	public PartnerMoneyController(PartnerAuthorizer auth, MoneyQueries queries, HoldReleaseService releases, SettingsService settings, BankService banks,
			PayoutAccountService accounts, WithdrawalService withdrawals, AppFeeService appFees) {
		this.auth = auth;
		this.queries = queries;
		this.releases = releases;
		this.settings = settings;
		this.banks = banks;
		this.accounts = accounts;
		this.withdrawals = withdrawals;
		this.appFees = appFees;
	}

	@GetMapping("/summary")
	public Map<String, Object> summary(HttpServletRequest request) {
		PartnerMember m = auth.member(request);
		List<UUID> apps = m.moneyApps();
		if (apps.isEmpty() && !m.owner()) {
			throw new ApiException(403, "forbidden");
		}
		releases.releaseDue(apps);
		PaymentSettings general = settings.get();
		List<Map<String, Object>> rows = queries.balanceRows(apps);
		// the fee each app's new payments get: the app's own fee when Adera set one, else the general fee
		Map<UUID, Map<String, Map<String, Integer>>> fees = appFees.effective(apps, general);
		for (Map<String, Object> row : rows) {
			Map<String, Integer> byMethod = fees.getOrDefault((UUID) row.get("appId"), general.feeBps()).get((String) row.get("currency"));
			row.put("feeBps", byMethod == null ? null : byMethod.get("card"));
		}
		Map<String, Object> out = MoneyQueries.summary(rows, queries.thisMonth(apps), general);
		Map<String, Object> feesOut = new LinkedHashMap<>();
		fees.forEach((app, f) -> feesOut.put(app.toString(), f));
		out.put("fees", feesOut);
		return out;
	}

	@GetMapping("/transactions")
	public Map<String, Object> transactions(HttpServletRequest request, @RequestParam(required = false) UUID appId, @RequestParam(required = false) String currency,
			@RequestParam(required = false) String status, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
			@RequestParam(required = false) String q, @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int limit) {
		MoneyQueries.TxFilter f = filter(request, appId, currency, status, from, to, q);
		MoneyQueries.TxPage page = queries.transactions(f, cursor, limit, false);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("items", page.items());
		out.put("nextCursor", page.nextCursor());
		return out;
	}

	@GetMapping("/transactions.csv")
	public ResponseEntity<byte[]> transactionsCsv(HttpServletRequest request, @RequestParam(required = false) UUID appId,
			@RequestParam(required = false) String currency, @RequestParam(required = false) String status, @RequestParam(required = false) String from,
			@RequestParam(required = false) String to, @RequestParam(required = false) String q) {
		MoneyQueries.TxFilter f = filter(request, appId, currency, status, from, to, q);
		StringBuilder csv = new StringBuilder(Csv.row(MoneyQueries.TX_CSV_HEADER));
		for (Map<String, Object> tx : queries.transactionsForExport(f, CSV_MAX_ROWS)) {
			csv.append(Csv.row(MoneyQueries.csvRow(tx)));
		}
		return csv(csv.toString(), "transactions.csv");
	}

	@GetMapping("/transactions/{paymentId}")
	public Map<String, Object> transaction(HttpServletRequest request, @PathVariable UUID paymentId) {
		PartnerMember m = auth.member(request);
		return queries.transaction(paymentId, m.moneyApps(), false);
	}

	@GetMapping("/statement")
	public Map<String, Object> statement(HttpServletRequest request, @RequestParam(required = false) UUID appId, @RequestParam(required = false) String currency,
			@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
		StatementArgs a = statementArgs(request, appId, currency, from, to);
		return queries.statement(a.appId(), a.currency(), a.from(), a.to());
	}

	@GetMapping("/statement.csv")
	public ResponseEntity<byte[]> statementCsv(HttpServletRequest request, @RequestParam(required = false) UUID appId,
			@RequestParam(required = false) String currency, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
		StatementArgs a = statementArgs(request, appId, currency, from, to);
		Map<String, Object> st = queries.statement(a.appId(), a.currency(), a.from(), a.to());
		StringBuilder csv = new StringBuilder(Csv.row(MoneyQueries.STATEMENT_CSV_HEADER));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> lines = (List<Map<String, Object>>) st.get("lines");
		for (Map<String, Object> line : lines) {
			csv.append(Csv.row(MoneyQueries.statementCsvRow(line)));
		}
		return csv(csv.toString(), "statement-" + a.currency() + ".csv");
	}

	// ---- payout accounts and banks ---------------------------------------------------------------------------------------

	@GetMapping("/banks")
	public List<Map<String, Object>> banks(HttpServletRequest request) {
		auth.member(request).requireAnyMoneyRead();
		return banks.list(true).stream().map(b -> {
			Map<String, Object> v = BankService.view(b);
			v.remove("visible");
			return v;
		}).toList();
	}

	@GetMapping("/payout-accounts")
	public List<Map<String, Object>> payoutAccounts(HttpServletRequest request) {
		PartnerMember m = auth.member(request);
		m.requireAnyMoneyRead();
		return accounts.listForPartner(m.partnerId()).stream().map(accounts::partnerView).toList();
	}

	@PostMapping("/payout-accounts/bank")
	@ResponseStatus(HttpStatus.CREATED)
	public Map<String, Object> addBank(HttpServletRequest request, @RequestBody Map<String, Object> body) {
		return accounts.partnerView(accounts.addBank(auth.member(request), body));
	}

	@PostMapping("/payout-accounts/stripe")
	@ResponseStatus(HttpStatus.CREATED)
	public Map<String, Object> addStripe(HttpServletRequest request, @RequestBody Map<String, Object> body) {
		PayoutAccountService.StripeOnboarding o = accounts.addStripe(auth.member(request), body);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("onboardingUrl", o.onboardingUrl());
		out.put("payoutAccount", accounts.partnerView(o.account()));
		return out;
	}

	@GetMapping("/payout-accounts/{id}/refresh")
	public Map<String, Object> refresh(HttpServletRequest request, @PathVariable UUID id) {
		PayoutAccountService.StripeOnboarding o = accounts.refresh(auth.member(request), id);
		Map<String, Object> out = accounts.partnerView(o.account());
		if (o.onboardingUrl() != null) {
			out.put("onboardingUrl", o.onboardingUrl());
		}
		return out;
	}

	@PatchMapping("/payout-accounts/{id}")
	public Map<String, Object> patch(HttpServletRequest request, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
		return accounts.partnerView(accounts.setDefault(auth.member(request), id, body));
	}

	@DeleteMapping("/payout-accounts/{id}")
	public Map<String, Object> delete(HttpServletRequest request, @PathVariable UUID id) {
		accounts.delete(auth.member(request), id);
		return Map.of("status", "deleted");
	}

	// ---- withdrawals -----------------------------------------------------------------------------------------------------

	@GetMapping("/withdrawals")
	public Map<String, Object> withdrawals(HttpServletRequest request, @RequestParam(required = false) UUID appId,
			@RequestParam(required = false) String status) {
		PartnerMember m = auth.member(request);
		if (appId != null) {
			m.requireMoneyRead(appId);
		}
		List<Map<String, Object>> items = withdrawals.listForPartner(m.partnerId(), m.moneyApps(), appId, status == null || status.isBlank() ? null : status.toUpperCase())
			.stream().map(w -> withdrawals.view(w, false)).toList();
		return Map.of("items", items);
	}

	@GetMapping("/withdrawals/{id}")
	public Map<String, Object> withdrawal(HttpServletRequest request, @PathVariable UUID id) {
		PartnerMember m = auth.member(request);
		WithdrawalService.Withdrawal w = withdrawals.find(id).filter(x -> x.partnerId().equals(m.partnerId()) && m.canReadMoney(x.appId()))
			.orElseThrow(ApiException::notFound);
		return withdrawals.view(w, false);
	}

	@PostMapping("/withdrawals")
	@ResponseStatus(HttpStatus.CREATED)
	public Map<String, Object> request(HttpServletRequest request, @RequestBody Map<String, Object> body) {
		return withdrawals.view(withdrawals.request(auth.member(request), body), false);
	}

	@PostMapping("/withdrawals/{id}/cancel")
	public Map<String, Object> cancel(HttpServletRequest request, @PathVariable UUID id) {
		return withdrawals.view(withdrawals.cancel(auth.member(request), id), false);
	}

	// ---- helpers ---------------------------------------------------------------------------------------------------------

	private MoneyQueries.TxFilter filter(HttpServletRequest request, UUID appId, String currency, String status, String from, String to, String q) {
		PartnerMember m = auth.member(request);
		if (appId != null) {
			m.requireMoneyRead(appId);
		}
		else if (m.moneyApps().isEmpty()) {
			throw new ApiException(403, "forbidden");
		}
		return MoneyQueries.filter(m.moneyApps(), appId, currency, status, from, to, q);
	}

	record StatementArgs(UUID appId, String currency, Instant from, Instant to) {
	}

	private StatementArgs statementArgs(HttpServletRequest request, UUID appId, String currency, String from, String to) {
		PartnerMember m = auth.member(request);
		Map<String, String> errors = new LinkedHashMap<>();
		UUID app = appId;
		if (app == null && m.moneyApps().size() == 1) {
			app = m.moneyApps().get(0);
		}
		if (app == null) {
			errors.put("appId", "required: which app's statement");
		}
		String cur = Fields.currency(currency);
		if (cur == null) {
			errors.put("currency", "required: USD or ETB");
		}
		Instant f = MoneyQueries.time(from, "from", errors, false);
		Instant t = MoneyQueries.time(to, "to", errors, true);
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		m.requireMoneyRead(app);
		return new StatementArgs(app, cur, f, t);
	}

	static ResponseEntity<byte[]> csv(String body, String filename) {
		return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
			.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
			.body(body.getBytes(StandardCharsets.UTF_8));
	}

}
