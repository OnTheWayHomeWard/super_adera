package app.adera.payment.payout;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import app.adera.payment.auth.PartnerMember;
import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.clients.AuditClient;
import app.adera.payment.clients.PartnerAccessClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Fields;
import app.adera.payment.common.Masking;
import app.adera.payment.config.PaymentProperties;
import app.adera.payment.settings.BankService;
import app.adera.payment.stripe.StripeFailure;
import app.adera.payment.stripe.StripeGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Where a partner's money goes. ETB: a bank account at a bank from the staff list (the number must match the bank's pattern);
 * staff approve it, then payouts go to it through the local payout provider. USD: a Stripe connected account (Accounts v2,
 * Express dashboard, recipient configuration), onboarded on Stripe's own pages; it is approved automatically as soon as Stripe
 * activates transfers to it (Stripe verified the partner), and staff can still disable (reject) it. A partner who already had an
 * approved account for the currency is CHANGING where money goes: the new account becomes usable only 48 hours after approval
 * (time to notice a takeover). When an account becomes approved, the partner's money in that currency is paid out automatically
 * ({@link PayoutAccountActivated}).
 *
 * <pre>
 * BANK   : PENDING_APPROVAL -> APPROVED | REJECTED ; any -> DISABLED (deleted by the owner)
 * STRIPE : NEEDS_STRIPE_ONBOARDING -> (stripe_transfers active, seen on refresh, a webhook or the periodic check) APPROVED ; -> REJECTED by staff
 * </pre>
 */
@Service
public class PayoutAccountService {

	private static final Logger log = LoggerFactory.getLogger(PayoutAccountService.class);

	public record PayoutAccount(UUID id, UUID partnerId, String currency, String kind, UUID bankId, String accountNumber, String accountHolder,
			String stripeAccountId, boolean stripeDetailsSubmitted, boolean stripePayoutsEnabled, String stripeTransfersStatus, String status, String statusNote,
			Instant usableFrom, boolean isDefault, UUID createdBy, UUID decidedBy, Instant decidedAt, Instant createdAt, Instant updatedAt) {

		public boolean usableAt(Instant now) {
			return "APPROVED".equals(status) && usableFrom != null && !usableFrom.isAfter(now);
		}

	}

	private static final Set<String> BANK_FIELDS = Set.of("currency", "bankId", "accountNumber", "accountHolder");

	private final JdbcClient jdbc;
	private final BankService banks;
	private final StripeGateway stripe;
	private final AuditClient audit;
	private final PaymentProperties props;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	public PayoutAccountService(JdbcClient jdbc, BankService banks, StripeGateway stripe, AuditClient audit, PaymentProperties props,
			ApplicationEventPublisher events, Clock clock) {
		this.jdbc = jdbc;
		this.banks = banks;
		this.stripe = stripe;
		this.audit = audit;
		this.props = props;
		this.events = events;
		this.clock = clock;
	}

	// ---- partner side ----------------------------------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public List<PayoutAccount> listForPartner(UUID partnerId) {
		return jdbc.sql("SELECT * FROM payout_account WHERE partner_id = :p AND status <> 'DISABLED' ORDER BY currency, created_at")
			.param("p", partnerId).query((rs, n) -> map(rs)).list();
	}

	@Transactional(readOnly = true)
	public PayoutAccount getForPartner(UUID partnerId, UUID id) {
		return find(id).filter(a -> a.partnerId().equals(partnerId) && !"DISABLED".equals(a.status())).orElseThrow(ApiException::notFound);
	}

	@Transactional
	public PayoutAccount addBank(PartnerMember member, Map<String, Object> body) {
		member.requireOwner();
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, BANK_FIELDS, errors);
		String currency = Fields.currency(body.get("currency"));
		if (!"ETB".equals(currency)) {
			errors.put("currency", "bank accounts are for ETB (USD is paid out through Stripe)");
		}
		UUID bankId = Fields.uuid(body.get("bankId"));
		BankService.Bank bank = bankId == null ? null : banks.find(bankId).filter(BankService.Bank::visible).orElse(null);
		if (bank == null) {
			errors.put("bankId", "required: one of the banks from GET /money/banks");
		}
		String number = body.get("accountNumber") instanceof String s ? s.replaceAll("[\\s-]", "") : null;
		if (number == null || number.isEmpty() || number.length() > 34) {
			errors.put("accountNumber", "required: the account number (up to 34 characters)");
		}
		else if (bank != null && !bank.accepts(number)) {
			errors.put("accountNumber", bank.accountNumberHint() == null ? "does not look like a " + bank.displayName() + " account number"
					: "does not match " + bank.displayName() + ": " + bank.accountNumberHint());
		}
		String holder = Fields.string(body.get("accountHolder"), 2, 140);
		if (holder == null || !Fields.printable(holder)) {
			errors.put("accountHolder", "required: the name on the account (2-140 characters)");
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		Integer duplicate = jdbc.sql("""
				SELECT count(*) FROM payout_account WHERE partner_id = :p AND kind = 'BANK' AND bank_id = :b AND account_number = :n
				  AND status IN ('PENDING_APPROVAL', 'APPROVED')""").param("p", member.partnerId()).param("b", bankId).param("n", number)
			.query(Integer.class).single();
		if (duplicate > 0) {
			throw ApiException.withFields(409, "duplicate_account", Map.of("accountNumber", "this account is already on your list"));
		}
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.sql("""
				INSERT INTO payout_account (id, partner_id, currency, kind, bank_id, account_number, account_holder, status, created_by, created_at, updated_at)
				VALUES (:id, :p, 'ETB', 'BANK', :b, :n, :h, 'PENDING_APPROVAL', :by, :now, :now)""")
			.param("id", id).param("p", member.partnerId()).param("b", bankId).param("n", number).param("h", holder).param("by", member.memberId())
			.param("now", now).update();
		PayoutAccount created = find(id).orElseThrow();
		Map<String, Object> meta = partnerMeta(member);
		meta.put("currency", "ETB");
		meta.put("kind", "BANK");
		meta.put("bank", bank.code());
		meta.put("account", Masking.account(number));
		audit.record(member.memberId().toString(), "PARTNER", "payout_account.add", "payout_account", id.toString(), meta, member.ip());
		return created;
	}

	public record StripeOnboarding(PayoutAccount account, String onboardingUrl) {
	}

	/**
	 * USD through Stripe: creates the connected account (Accounts v2) once per partner, in the partner company's country, named after
	 * the company, with the owner's email as contact (a second call re-issues a fresh onboarding link for the same account), and
	 * answers the one-time onboarding link.
	 */
	@Transactional
	public StripeOnboarding addStripe(PartnerMember member, Map<String, Object> body) {
		member.requireOwner();
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("currency"), errors);
		if (!"USD".equals(Fields.currency(body.get("currency")))) {
			errors.put("currency", "Stripe payout accounts are for USD");
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		// one Stripe account per partner, even when the owner double-clicks: serialise this partner's calls
		jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:k))").param("k", "stripe-payout-" + member.partnerId()).query((rs, n) -> 1).list();
		Optional<PayoutAccount> existing = jdbc.sql("""
				SELECT * FROM payout_account WHERE partner_id = :p AND kind = 'STRIPE' AND status <> 'DISABLED' ORDER BY created_at DESC LIMIT 1""")
			.param("p", member.partnerId()).query((rs, n) -> map(rs)).optional();
		PayoutAccount account;
		if (existing.isPresent() && "REJECTED".equals(existing.get().status())) {
			throw new ApiException(409, "payout_account_rejected", Map.of("statusNote", String.valueOf(existing.get().statusNote())));
		}
		if (existing.isPresent()) {
			account = existing.get();
		}
		else {
			UUID id = UUID.randomUUID();
			String stripeId;
			try {
				PartnerAccessClient.Company company = member.access().company();
				String country = company != null && company.country() != null && company.country().matches("^[A-Za-z]{2}$") ? company.country()
						: props.stripeConnectCountry();
				stripeId = stripe.createRecipientAccount(new StripeGateway.NewAccount(country, member.access().email(),
						company == null ? null : company.displayName(), Map.of("partnerId", member.partnerId().toString(), "payoutAccountId", id.toString())),
						"payout-account-" + id);
			}
			catch (StripeFailure e) {
				throw providerError(e);
			}
			Timestamp now = Timestamp.from(clock.instant());
			jdbc.sql("""
					INSERT INTO payout_account (id, partner_id, currency, kind, stripe_account_id, status, created_by, created_at, updated_at)
					VALUES (:id, :p, 'USD', 'STRIPE', :s, 'NEEDS_STRIPE_ONBOARDING', :by, :now, :now)""")
				.param("id", id).param("p", member.partnerId()).param("s", stripeId).param("by", member.memberId()).param("now", now).update();
			account = find(id).orElseThrow();
			Map<String, Object> meta = partnerMeta(member);
			meta.put("currency", "USD");
			meta.put("kind", "STRIPE");
			meta.put("stripeAccountId", stripeId);
			audit.record(member.memberId().toString(), "PARTNER", "payout_account.add", "payout_account", id.toString(), meta, member.ip());
		}
		String url = "NEEDS_STRIPE_ONBOARDING".equals(account.status()) ? onboardingLink(account) : null;
		return new StripeOnboarding(refreshFromStripe(account), url);
	}

	/** Re-reads the connected account from Stripe (after the partner comes back from onboarding). */
	@Transactional
	public StripeOnboarding refresh(PartnerMember member, UUID id) {
		member.requireAnyMoneyRead();
		PayoutAccount account = getForPartner(member.partnerId(), id);
		if (!"STRIPE".equals(account.kind())) {
			return new StripeOnboarding(account, null);
		}
		PayoutAccount updated = refreshFromStripe(account);
		String url = "NEEDS_STRIPE_ONBOARDING".equals(updated.status()) && member.owner() ? onboardingLink(updated) : null;
		return new StripeOnboarding(updated, url);
	}

	/** Also called for Stripe's account webhooks (v1 account.updated, v2 account events). Unknown accounts are ignored. */
	@Transactional
	public void refreshByStripeId(String stripeAccountId) {
		jdbc.sql("SELECT * FROM payout_account WHERE stripe_account_id = :s").param("s", stripeAccountId).query((rs, n) -> map(rs)).optional()
			.ifPresent(this::refreshFromStripe);
	}

	/** Stripe accounts still onboarding (made in the last 30 days): the periodic check, so a missed webhook never leaves one waiting. */
	@Transactional(readOnly = true)
	public List<String> stillOnboarding() {
		return jdbc.sql("""
				SELECT stripe_account_id FROM payout_account WHERE kind = 'STRIPE' AND status IN ('NEEDS_STRIPE_ONBOARDING', 'PENDING_APPROVAL')
				  AND created_at > :since ORDER BY updated_at LIMIT 100""").param("since", Timestamp.from(clock.instant().minus(Duration.ofDays(30))))
			.query(String.class).list();
	}

	/**
	 * Reads the connected account from Stripe and records its state. Once stripe_transfers is active, an account still onboarding (or
	 * waiting for staff, from before automatic approval) is APPROVED automatically: Stripe has verified the partner. Must run in a
	 * transaction.
	 */
	private PayoutAccount refreshFromStripe(PayoutAccount account) {
		StripeGateway.Account remote;
		try {
			remote = stripe.retrieveAccount(account.stripeAccountId());
		}
		catch (StripeFailure e) {
			log.warn("payout account {}: could not read Stripe account: {}", account.id(), e.getMessage());
			return account;
		}
		PayoutAccount locked = lock(account.id());
		Instant now = clock.instant();
		jdbc.sql("""
				UPDATE payout_account SET stripe_details_submitted = :d, stripe_payouts_enabled = :p, stripe_transfers_status = :t, updated_at = :now
				WHERE id = :id""")
			.param("d", !remote.requirementsDue()).param("p", remote.payoutsActive()).param("t", remote.transfersStatus()).param("now", Timestamp.from(now))
			.param("id", account.id()).update();
		if (remote.transfersActive() && Set.of("NEEDS_STRIPE_ONBOARDING", "PENDING_APPROVAL").contains(locked.status())) {
			Instant usableFrom = activate(locked, null, "Stripe verified the account and activated transfers", now);
			log.info("payout account {} (partner {}): Stripe transfers active -> APPROVED, usable from {}", locked.id(), locked.partnerId(), usableFrom);
		}
		return find(account.id()).orElseThrow();
	}

	/**
	 * APPROVED from now; usable at once, or after the waiting period when the partner is changing where money goes. Becomes the
	 * default when the partner has none for the currency. Publishes {@link PayoutAccountActivated}. Returns usable_from.
	 */
	private Instant activate(PayoutAccount account, UUID decidedBy, String note, Instant now) {
		// changing where money goes (the partner already had an approved account for this currency): a waiting period
		Integer before = jdbc.sql("""
				SELECT count(*) FROM payout_account WHERE partner_id = :p AND currency = :c AND id <> :id AND decided_at IS NOT NULL
				  AND status IN ('APPROVED', 'DISABLED') AND (decided_by IS NOT NULL OR kind = 'STRIPE')""")
			.param("p", account.partnerId()).param("c", account.currency()).param("id", account.id()).query(Integer.class).single();
		Instant usableFrom = before > 0 ? now.plus(Duration.ofHours(props.changedAccountWaitHours())) : now;
		Integer defaults = jdbc.sql("SELECT count(*) FROM payout_account WHERE partner_id = :p AND currency = :c AND is_default AND status <> 'DISABLED'")
			.param("p", account.partnerId()).param("c", account.currency()).query(Integer.class).single();
		jdbc.sql("""
				UPDATE payout_account SET status = 'APPROVED', status_note = :note, usable_from = :u, decided_by = :by, decided_at = :now,
				  is_default = :def, updated_at = :now WHERE id = :id""")
			.param("note", note).param("u", Timestamp.from(usableFrom)).param("by", decidedBy).param("now", Timestamp.from(now))
			.param("def", defaults == 0).param("id", account.id()).update();
		events.publishEvent(new PayoutAccountActivated(account.partnerId(), account.currency(), account.id()));
		return usableFrom;
	}

	private String onboardingLink(PayoutAccount account) {
		String base = props.portalUrl().replaceAll("/+$", "") + "/money/payout-accounts?stripe=";
		try {
			return stripe.createAccountLink(account.stripeAccountId(), base + "return&id=" + account.id(), base + "refresh&id=" + account.id());
		}
		catch (StripeFailure e) {
			throw providerError(e);
		}
	}

	@Transactional
	public PayoutAccount setDefault(PartnerMember member, UUID id, Map<String, Object> body) {
		member.requireOwner();
		if (!(body.get("isDefault") instanceof Boolean flag) || body.size() != 1) {
			throw ApiException.validation("isDefault", "required: true or false (the only field)");
		}
		PayoutAccount account = getForPartner(member.partnerId(), id);
		if (flag) {
			if (!"APPROVED".equals(account.status())) {
				throw new ApiException(409, "payout_account_not_approved");
			}
			jdbc.sql("UPDATE payout_account SET is_default = FALSE, updated_at = now() WHERE partner_id = :p AND currency = :c AND is_default")
				.param("p", member.partnerId()).param("c", account.currency()).update();
		}
		jdbc.sql("UPDATE payout_account SET is_default = :d, updated_at = :now WHERE id = :id").param("d", flag)
			.param("now", Timestamp.from(clock.instant())).param("id", id).update();
		Map<String, Object> meta = partnerMeta(member);
		meta.put("isDefault", flag);
		audit.record(member.memberId().toString(), "PARTNER", "payout_account.default", "payout_account", id.toString(), meta, member.ip());
		return find(id).orElseThrow();
	}

	/** Disables the account (kept for the history of withdrawals). Refused while a withdrawal to it is still open. */
	@Transactional
	public void delete(PartnerMember member, UUID id) {
		member.requireOwner();
		PayoutAccount account = getForPartner(member.partnerId(), id);
		Integer open = jdbc.sql("SELECT count(*) FROM withdrawal WHERE payout_account_id = :id AND status IN (:open)").param("id", id)
			.param("open", WithdrawalService.OPEN).query(Integer.class).single();
		if (open > 0) {
			throw new ApiException(409, "payout_account_in_use");
		}
		jdbc.sql("UPDATE payout_account SET status = 'DISABLED', is_default = FALSE, updated_at = :now WHERE id = :id")
			.param("now", Timestamp.from(clock.instant())).param("id", id).update();
		Map<String, Object> meta = partnerMeta(member);
		meta.put("previousStatus", account.status());
		audit.record(member.memberId().toString(), "PARTNER", "payout_account.delete", "payout_account", id.toString(), meta, member.ip());
	}

	// ---- staff side ------------------------------------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public List<PayoutAccount> listForStaff(String status, UUID partnerId) {
		return jdbc.sql("""
				SELECT * FROM payout_account WHERE (CAST(:s AS text) IS NULL OR status = :s) AND (CAST(:p AS uuid) IS NULL OR partner_id = :p)
				ORDER BY created_at DESC LIMIT 500""").param("s", status).param("p", partnerId).query((rs, n) -> map(rs)).list();
	}

	@Transactional
	public PayoutAccount approve(UUID id, Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		PayoutAccount account = lock(id);
		if (!"PENDING_APPROVAL".equals(account.status())) {
			throw new ApiException(409, "invalid_state", Map.of("status", account.status()));
		}
		String note = optionalText(body, "note");
		Instant now = clock.instant();
		Instant usableFrom = activate(account, actor.id(), note, now);
		boolean changed = usableFrom.isAfter(now);
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", account.partnerId());
		meta.put("currency", account.currency());
		meta.put("kind", account.kind());
		meta.put("usableFrom", usableFrom.toString());
		meta.put("changedAccount", changed);
		meta.put("note", note);
		audit.record(actor.id().toString(), actor.role().name(), "payout_account.approve", "payout_account", id.toString(), meta, actor.ip());
		return find(id).orElseThrow();
	}

	@Transactional
	public PayoutAccount reject(UUID id, Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		PayoutAccount account = lock(id);
		if (!Set.of("PENDING_APPROVAL", "NEEDS_STRIPE_ONBOARDING", "APPROVED").contains(account.status())) {
			throw new ApiException(409, "invalid_state", Map.of("status", account.status()));
		}
		String reason = Fields.string(body.get("reason"), 3, 500);
		if (reason == null) {
			throw ApiException.validation("reason", "required: 3-500 characters (the partner sees it)");
		}
		Integer open = jdbc.sql("SELECT count(*) FROM withdrawal WHERE payout_account_id = :id AND status IN (:open)").param("id", id)
			.param("open", WithdrawalService.OPEN).query(Integer.class).single();
		if (open > 0) {
			throw new ApiException(409, "payout_account_in_use");
		}
		jdbc.sql("""
				UPDATE payout_account SET status = 'REJECTED', status_note = :r, is_default = FALSE, decided_by = :by, decided_at = :now, updated_at = :now
				WHERE id = :id""").param("r", reason).param("by", actor.id()).param("now", Timestamp.from(clock.instant())).param("id", id).update();
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", account.partnerId());
		meta.put("previousStatus", account.status());
		meta.put("reason", reason);
		audit.record(actor.id().toString(), actor.role().name(), "payout_account.reject", "payout_account", id.toString(), meta, actor.ip());
		return find(id).orElseThrow();
	}

	// ---- shared ----------------------------------------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public Optional<PayoutAccount> find(UUID id) {
		return jdbc.sql("SELECT * FROM payout_account WHERE id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
	}

	/** The partner's default account for the currency, if it is APPROVED (it may still be waiting for usable_from). */
	@Transactional(readOnly = true)
	public Optional<PayoutAccount> defaultAccount(UUID partnerId, String currency) {
		return jdbc.sql("SELECT * FROM payout_account WHERE partner_id = :p AND currency = :c AND is_default AND status = 'APPROVED' LIMIT 1")
			.param("p", partnerId).param("c", currency).query((rs, n) -> map(rs)).optional();
	}

	PayoutAccount lock(UUID id) {
		return jdbc.sql("SELECT * FROM payout_account WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> map(rs)).optional()
			.orElseThrow(ApiException::notFound);
	}

	/** What a partner sees: the number masked. */
	public Map<String, Object> partnerView(PayoutAccount a) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", a.id());
		out.put("partnerId", a.partnerId());
		out.put("currency", a.currency());
		out.put("kind", a.kind());
		if (a.bankId() != null) {
			Map<String, Object> bank = new LinkedHashMap<>();
			bank.put("id", a.bankId());
			banks.find(a.bankId()).ifPresent(b -> {
				bank.put("code", b.code());
				bank.put("name", b.name());
			});
			out.put("bank", bank);
		}
		else {
			out.put("bank", null);
		}
		out.put("accountMasked", "BANK".equals(a.kind()) ? Masking.account(a.accountNumber()) : maskStripe(a.stripeAccountId()));
		out.put("accountHolder", a.accountHolder());
		out.put("status", a.status());
		out.put("statusNote", a.statusNote());
		out.put("usableFrom", a.usableFrom());
		out.put("usableNow", a.usableAt(clock.instant()));
		out.put("isDefault", a.isDefault());
		if ("STRIPE".equals(a.kind())) {
			Map<String, Object> s = new LinkedHashMap<>();
			s.put("accountId", a.stripeAccountId());
			s.put("detailsSubmitted", a.stripeDetailsSubmitted());
			s.put("payoutsEnabled", a.stripePayoutsEnabled());
			s.put("transfersStatus", a.stripeTransfersStatus());
			s.put("transfersActive", "active".equals(a.stripeTransfersStatus()));
			out.put("stripe", s);
		}
		out.put("createdAt", a.createdAt());
		out.put("decidedAt", a.decidedAt());
		return out;
	}

	/** What staff see: everything, including the full account number they pay to. */
	public Map<String, Object> staffView(PayoutAccount a) {
		Map<String, Object> out = partnerView(a);
		out.put("accountNumber", a.accountNumber());
		out.put("createdBy", a.createdBy());
		out.put("decidedBy", a.decidedBy());
		out.put("updatedAt", a.updatedAt());
		return out;
	}

	/** The account as a withdrawal records it (what staff pay to, even if the account changes later). */
	public Map<String, Object> snapshot(PayoutAccount a) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", a.id());
		out.put("kind", a.kind());
		out.put("currency", a.currency());
		if (a.bankId() != null) {
			banks.find(a.bankId()).ifPresent(b -> {
				out.put("bankId", b.id());
				out.put("bankCode", b.code());
				out.put("bankName", b.displayName());
			});
		}
		out.put("accountNumber", a.accountNumber());
		out.put("accountMasked", "BANK".equals(a.kind()) ? Masking.account(a.accountNumber()) : maskStripe(a.stripeAccountId()));
		out.put("accountHolder", a.accountHolder());
		out.put("stripeAccountId", a.stripeAccountId());
		return out;
	}

	private static String maskStripe(String id) {
		return id == null ? null : "Stripe " + Masking.account(id);
	}

	static ApiException providerError(StripeFailure e) {
		log.warn("stripe: {}", e.getMessage());
		return e.temporary() ? new ApiException(503, "provider_unavailable")
				: new ApiException(502, "provider_error", Map.of("providerCode", e.code(), "providerMessage", e.providerMessage()));
	}

	private static Map<String, Object> partnerMeta(PartnerMember member) {
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("partnerId", member.partnerId());
		return meta;
	}

	static String optionalText(Map<String, Object> body, String field) {
		Object v = body == null ? null : body.get(field);
		if (v == null) {
			return null;
		}
		String s = Fields.string(v, 0, 500);
		if (s == null) {
			throw ApiException.validation(field, "text up to 500 characters");
		}
		return s.isEmpty() ? null : s;
	}

	private static PayoutAccount map(ResultSet rs) throws SQLException {
		return new PayoutAccount(rs.getObject("id", UUID.class), rs.getObject("partner_id", UUID.class), rs.getString("currency"), rs.getString("kind"),
				rs.getObject("bank_id", UUID.class), rs.getString("account_number"), rs.getString("account_holder"), rs.getString("stripe_account_id"),
				rs.getBoolean("stripe_details_submitted"), rs.getBoolean("stripe_payouts_enabled"), rs.getString("stripe_transfers_status"),
				rs.getString("status"), rs.getString("status_note"),
				instant(rs, "usable_from"), rs.getBoolean("is_default"), rs.getObject("created_by", UUID.class), rs.getObject("decided_by", UUID.class),
				instant(rs, "decided_at"), instant(rs, "created_at"), instant(rs, "updated_at"));
	}

	static Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp t = rs.getTimestamp(column);
		return t == null ? null : t.toInstant();
	}

}
