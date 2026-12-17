package app.adera.payment.payment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

import app.adera.payment.auth.PartnerCaller;
import app.adera.payment.clients.RegistryClient;
import app.adera.payment.clients.UserDirectoryClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Fields;
import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.config.PaymentProperties;
import app.adera.payment.ledger.LedgerService;
import app.adera.payment.settings.AppFeeService;
import app.adera.payment.settings.PaymentSettings;
import app.adera.payment.settings.SettingsService;
import app.adera.payment.stripe.StripeFailure;
import app.adera.payment.stripe.StripeGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Card payments: a mini app's backend creates one (signed, idempotent), the user opens it in the super app, pays in the Stripe
 * payment sheet, and the result is read back from Stripe (confirm, webhook, reconcile job) - Stripe is the truth, never the
 * phone. Success is recorded in the ledger exactly once (row lock on the payment, unique journal per payment) and reported to
 * the app by a signed callback through the outbox. See {@link PaymentStateMachine} for the statuses.
 */
@Service
public class PaymentService {

	private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

	public record Payment(UUID id, UUID appId, String environment, String keyId, UUID userId, String userAlias, String orderRef,
			Map<String, Object> description, Map<String, Object> metadata, long amount, String currency, String method, int feeBps, Long fee, Long net,
			String status, String idempotencyKey, String requestHash, String provider, String providerIntentId, String cardBrand, String cardLast4,
			String failureCode, String failureMessage, Instant expiresAt, Instant paidAt, Instant availableAt, Instant releasedAt, Instant createdAt,
			Instant updatedAt) {
	}

	/** {@code status} 201 for a new payment, 200 for a repeat of the same request (same idempotencyKey and body). */
	public record Created(int status, Payment payment) {
	}

	static final Set<String> CREATE_FIELDS = Set.of("amount", "currency", "userAlias", "orderRef", "description", "idempotencyKey", "metadata");
	static final long MAX_AMOUNT = 99_999_999L; // Stripe's limit (8 digits)
	/** Stripe's card minimum is about 0.50 USD; for USD we refuse below it at once instead of at checkout. */
	static final long USD_MINIMUM = 50;
	private static final Pattern ALIAS = Pattern.compile("^u_p_[A-Za-z0-9_]{1,60}$");
	private static final Pattern IDEMPOTENCY = Pattern.compile("^[A-Za-z0-9_.:-]{1,100}$");
	private static final int MAX_METADATA = 2048;

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final RegistryClient registry;
	private final UserDirectoryClient users;
	private final SettingsService settings;
	private final AppFeeService appFees;
	private final StripeGateway stripe;
	private final LedgerService ledger;
	private final CallbackOutbox outbox;
	private final app.adera.payment.payout.AutoPayoutService autoPayouts;
	private final PaymentProperties props;
	private final TransactionTemplate tx;
	private final Clock clock;

	public PaymentService(JdbcClient jdbc, JsonMapper json, RegistryClient registry, UserDirectoryClient users, SettingsService settings, AppFeeService appFees,
			StripeGateway stripe, LedgerService ledger, CallbackOutbox outbox, app.adera.payment.payout.AutoPayoutService autoPayouts, PaymentProperties props,
			TransactionTemplate tx, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.registry = registry;
		this.users = users;
		this.settings = settings;
		this.appFees = appFees;
		this.stripe = stripe;
		this.ledger = ledger;
		this.outbox = outbox;
		this.autoPayouts = autoPayouts;
		this.props = props;
		this.tx = tx;
		this.clock = clock;
	}

	// ---- create (mini app backend, signed) -------------------------------------------------------------------------------

	public Created create(PartnerCaller caller, Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, CREATE_FIELDS, errors);
		Long amount = Fields.longValue(body.get("amount"));
		if (amount == null || amount < 1 || amount > MAX_AMOUNT) {
			errors.put("amount", "required: a whole number of minor units (cents, santim), 1 to " + MAX_AMOUNT);
		}
		String currency = Fields.currency(body.get("currency"));
		if (currency == null || !(body.get("currency") instanceof String raw && raw.equals(currency))) {
			errors.put("currency", "required: USD or ETB");
			currency = null;
		}
		String alias = body.get("userAlias") instanceof String s && ALIAS.matcher(s).matches() ? s : null;
		if (alias == null) {
			errors.put("userAlias", "required: the user's id for your app (u_p_...)");
		}
		String orderRef = Fields.string(body.get("orderRef"), 1, 100);
		if (orderRef == null || !Fields.printable(orderRef)) {
			errors.put("orderRef", "required: your order reference, 1-100 characters");
		}
		Map<String, Object> description = null;
		if (body.get("description") != null) {
			description = description(body.get("description"), errors);
		}
		String idem = body.get("idempotencyKey") instanceof String s && IDEMPOTENCY.matcher(s).matches() ? s : null;
		if (idem == null) {
			errors.put("idempotencyKey", "required: 1-100 letters, digits or _ . : - (send the same key when you retry)");
		}
		Map<String, Object> metadata = null;
		if (body.get("metadata") != null) {
			if (body.get("metadata") instanceof Map<?, ?> m) {
				@SuppressWarnings("unchecked")
				Map<String, Object> mm = (Map<String, Object>) m;
				if (json.writeValueAsString(mm).getBytes(StandardCharsets.UTF_8).length > MAX_METADATA) {
					errors.put("metadata", "at most 2 KB of JSON");
				}
				else {
					metadata = mm;
				}
			}
			else {
				errors.put("metadata", "must be a JSON object (at most 2 KB)");
			}
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		String hash = requestHash(amount, currency, alias, orderRef, description, metadata);
		Optional<Payment> existing = findByIdempotency(caller.appId(), idem);
		if (existing.isPresent()) {
			return replay(existing.get(), hash);
		}

		if (!caller.can("pay.request")) {
			throw new ApiException(403, "capability_not_granted", Map.of("capability", "pay.request"));
		}
		PaymentSettings s = settings.get();
		if (s.paymentsKillAll()) {
			throw new ApiException(503, "payments_disabled");
		}
		if (!s.stripeEnabled()) {
			throw new ApiException(403, "provider_disabled", Map.of("fields", Map.of("currency", "card payments are switched off")));
		}
		RegistryClient.AppPaymentInfo app = registry.app(caller.appId()).orElseThrow(() -> new ApiException(403, "unknown_app"));
		if (!app.currencies().contains(currency)) {
			throw ApiException.withFields(400, "currency_not_allowed", Map.of("currency",
					app.currencies().isEmpty() ? "your app may not take payments yet (no currency allowed)" : "allowed: " + String.join(", ", app.currencies())));
		}
		long min = Math.max(app.minAmountMinor() == null ? 1 : app.minAmountMinor(), "USD".equals(currency) ? USD_MINIMUM : 1);
		if (amount < min) {
			throw new ApiException(400, "amount_below_minimum", Map.of("fields", Map.of("amount", "at least " + min + " (minor units)"), "minimum", min));
		}
		if (app.maxAmountMinor() != null && amount > app.maxAmountMinor()) {
			throw new ApiException(400, "amount_above_maximum",
					Map.of("fields", Map.of("amount", "at most " + app.maxAmountMinor() + " (minor units)"), "maximum", app.maxAmountMinor()));
		}
		UUID userId = users.resolve(caller.appId(), alias).orElseThrow(() -> new ApiException(422, "user_unreachable"));

		// the app's own fee if it has one, else the general fee; frozen on the payment (a later change does not touch it)
		int feeBps = appFees.effectiveBps(caller.appId(), s, currency, "card");
		UUID id = UUID.randomUUID();
		Instant now = clock.instant();
		try {
			String cur = currency;
			Map<String, Object> desc = description;
			Map<String, Object> meta = metadata;
			tx.executeWithoutResult(st -> jdbc.sql("""
					INSERT INTO payment (id, app_id, environment, key_id, user_id, user_alias, order_ref, description, metadata, amount, currency, method,
					  fee_bps, status, idempotency_key, request_hash, provider, expires_at, created_at, updated_at)
					VALUES (:id, :app, :env, :key, :user, :alias, :ref, CAST(:desc AS jsonb), CAST(:meta AS jsonb), :amount, :cur, 'card', :bps, 'CREATED',
					  :idem, :hash, 'stripe', :exp, :now, :now)""")
				.param("id", id).param("app", caller.appId()).param("env", caller.environment()).param("key", caller.keyId()).param("user", userId)
				.param("alias", alias).param("ref", orderRef).param("desc", desc == null ? null : json.writeValueAsString(desc))
				.param("meta", meta == null ? null : json.writeValueAsString(meta)).param("amount", amount).param("cur", cur)
				.param("bps", feeBps).param("idem", idem).param("hash", hash)
				.param("exp", Timestamp.from(now.plus(Duration.ofMinutes(props.paymentTtlMinutes())))).param("now", Timestamp.from(now)).update());
		}
		catch (DuplicateKeyException e) {
			// the same request raced us: answer like a repeat
			return replay(findByIdempotency(caller.appId(), idem).orElseThrow(), hash);
		}
		return new Created(201, find(id).orElseThrow());
	}

	private Created replay(Payment existing, String hash) {
		if (!existing.requestHash().equals(hash)) {
			throw new ApiException(409, "idempotency_key_reused");
		}
		return new Created(200, existing);
	}

	private static Map<String, Object> description(Object raw, Map<String, String> errors) {
		if (raw instanceof Map<?, ?> m && m.get("en") instanceof String en && !en.isBlank() && en.length() <= 200 && Fields.printable(en)) {
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("en", en.trim());
			for (Map.Entry<?, ?> e : m.entrySet()) {
				String lang = String.valueOf(e.getKey());
				if (lang.equals("en")) {
					continue;
				}
				if (!lang.matches("^[a-z]{2}$") || !(e.getValue() instanceof String v) || v.isBlank() || v.length() > 200 || !Fields.printable(v)) {
					errors.put("description", "per language (en required, am, om ...): text up to 200 characters");
					return null;
				}
				out.put(lang, v.trim());
			}
			return out;
		}
		errors.put("description", "{\"en\": \"what the user pays for\", \"am\": \"...\"} (en required, up to 200 characters)");
		return null;
	}

	String requestHash(Long amount, String currency, String alias, String orderRef, Map<String, Object> description, Map<String, Object> metadata) {
		Map<String, Object> canonical = new TreeMap<>();
		canonical.put("amount", amount);
		canonical.put("currency", currency);
		canonical.put("userAlias", alias);
		canonical.put("orderRef", orderRef);
		canonical.put("description", description == null ? null : new TreeMap<>(description));
		canonical.put("metadata", metadata == null ? null : json.writeValueAsString(new TreeMap<>(metadata)));
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8)));
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	// ---- the super app user ----------------------------------------------------------------------------------------------

	/** The user's own payment; anybody else's answers 404 (as if it did not exist). */
	public Payment forUser(UUID paymentId, UUID userId) {
		return find(paymentId).filter(p -> p.userId().equals(userId)).orElseThrow(ApiException::notFound);
	}

	/** {@code methods} is empty while card payments are switched off. */
	public Map<String, Object> userView(Payment p) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("paymentId", p.id());
		Map<String, Object> app = new LinkedHashMap<>();
		app.put("id", p.appId());
		try {
			registry.app(p.appId()).ifPresent(a -> {
				app.put("name", a.displayName());
				app.put("names", a.name());
				app.put("logoUrl", a.logoUrl());
			});
		}
		catch (UpstreamUnavailableException e) {
			log.warn("payment {}: app details unavailable: {}", p.id(), e.getMessage());
		}
		app.putIfAbsent("name", null);
		app.putIfAbsent("logoUrl", null);
		out.put("app", app);
		out.put("orderRef", p.orderRef());
		out.put("description", p.description());
		out.put("amount", p.amount());
		out.put("currency", p.currency());
		out.put("status", p.status());
		out.put("expiresAt", p.expiresAt());
		out.put("failureCode", p.failureCode());
		out.put("cardBrand", p.cardBrand());
		out.put("cardLast4", p.cardLast4());
		PaymentSettings s = settings.get();
		boolean open = Set.of("CREATED", "REQUIRES_ACTION").contains(p.status()) && !s.paymentsKillAll() && s.stripeEnabled();
		out.put("methods", open ? List.of(Map.of("key", "card", "label", "Card")) : List.of());
		return out;
	}

	public record Checkout(String publishableKey, String clientSecret, String paymentIntentId, long amount, String currency) {
	}

	/** Creates the Stripe PaymentIntent (once: opening the payment again answers the same intent) and returns what the payment sheet needs. */
	public Checkout checkout(UUID paymentId, UUID userId, Map<String, Object> body) {
		Object method = body == null ? null : body.get("method");
		if (method != null && !"card".equals(method)) {
			throw ApiException.validation("method", "card is the only method");
		}
		Payment p = forUser(paymentId, userId);
		PaymentSettings s = settings.get();
		if (s.paymentsKillAll()) {
			throw new ApiException(503, "payments_disabled");
		}
		if (!s.stripeEnabled()) {
			throw new ApiException(403, "provider_disabled");
		}
		if (!Set.of("CREATED", "REQUIRES_ACTION").contains(p.status())) {
			throw new ApiException(409, "payment_not_open", Map.of("status", p.status()));
		}
		if (!p.expiresAt().isAfter(clock.instant())) {
			throw new ApiException(409, "payment_expired");
		}
		StripeGateway.Intent intent;
		try {
			if (p.providerIntentId() != null) {
				intent = stripe.retrievePaymentIntent(p.providerIntentId());
				if ("canceled".equals(intent.status()) || "succeeded".equals(intent.status())) {
					applyIntent(p.id(), intent, PaymentStateMachine.Source.OBSERVED);
					throw new ApiException(409, "payment_not_open", Map.of("status", find(p.id()).orElseThrow().status()));
				}
			}
			else {
				Map<String, String> meta = new LinkedHashMap<>();
				meta.put("paymentId", p.id().toString());
				meta.put("appId", p.appId().toString());
				meta.put("orderRef", p.orderRef());
				meta.put("environment", p.environment());
				intent = stripe.createPaymentIntent(p.amount(), p.currency(), "Adera payment " + p.orderRef(), meta, "payment-" + p.id());
				jdbc.sql("UPDATE payment SET provider_intent_id = :pi, updated_at = :now WHERE id = :id AND provider_intent_id IS NULL")
					.param("pi", intent.id()).param("now", Timestamp.from(clock.instant())).param("id", p.id()).update();
			}
		}
		catch (StripeFailure e) {
			log.warn("payment {}: checkout refused by the provider: {}", p.id(), e.getMessage());
			if (e.temporary()) {
				throw new ApiException(503, "provider_unavailable");
			}
			throw new ApiException(422, "provider_refused", Map.of("providerCode", e.code()));
		}
		return new Checkout(props.stripePublishableKey(), intent.clientSecret(), intent.id(), p.amount(), p.currency());
	}

	/** The payment sheet closed: ask Stripe what happened (never trust the phone) and apply it. */
	public Payment confirm(UUID paymentId, UUID userId) {
		Payment p = forUser(paymentId, userId);
		if (p.providerIntentId() == null) {
			return p;
		}
		StripeGateway.Intent intent;
		try {
			intent = stripe.retrievePaymentIntent(p.providerIntentId());
		}
		catch (StripeFailure e) {
			throw e.temporary() ? new ApiException(503, "provider_unavailable") : new ApiException(502, "provider_error");
		}
		return applyIntent(p.id(), intent, PaymentStateMachine.Source.CONFIRM);
	}

	// ---- applying what Stripe says ---------------------------------------------------------------------------------------

	/**
	 * Moves the payment according to its intent, in one transaction under the payment's row lock: success posts the ledger journal
	 * and queues payment.succeeded; failure (and expiry) queues payment.failed. Safe to call any number of times. After a success is
	 * committed, the net is paid out to the partner automatically ({@link app.adera.payment.payout.AutoPayoutService}).
	 */
	public Payment applyIntent(UUID paymentId, StripeGateway.Intent intent, PaymentStateMachine.Source source) {
		String[] cancelAfter = { null };
		boolean[] succeeded = { false };
		Payment result = tx.execute(st -> {
			Payment p = lock(paymentId);
			if (intent.metadata() != null && intent.metadata().get("paymentId") != null && !paymentId.toString().equals(intent.metadata().get("paymentId"))) {
				log.error("payment {}: intent {} belongs to payment {}; ignored", paymentId, intent.id(), intent.metadata().get("paymentId"));
				return p;
			}
			PaymentStateMachine.Decision d = PaymentStateMachine.next(p.status(), intent.status(), intent.errorCode() != null, source);
			Instant now = clock.instant();
			if ("SUCCEEDED".equals(d.status()) && !"SUCCEEDED".equals(p.status())) {
				if (intent.amount() != p.amount() || (intent.currency() != null && !intent.currency().equalsIgnoreCase(p.currency()))) {
					log.error("payment {}: intent {} is {} {} but the payment is {} {}; NOT recorded, check by hand", p.id(), intent.id(), intent.amount(),
							intent.currency(), p.amount(), p.currency());
					return p;
				}
				if (!"CREATED".equals(p.status()) && PaymentStateMachine.TERMINAL.contains(p.status())) {
					log.warn("payment {}: was {} but Stripe says succeeded: recording the money", p.id(), p.status());
				}
				PaymentSettings s = settings.get();
				long fee = PaymentSettings.fee(p.amount(), p.feeBps());
				long net = p.amount() - fee;
				Instant availableAt = now.plus(Duration.ofDays(s.holdDays()));
				jdbc.sql("""
													UPDATE payment SET status = 'SUCCEEDED', fee = :fee, net = :net, paid_at = :now, available_at = :avail, card_brand = :brand,
							  card_last4 = :last4, failure_code = NULL, failure_message = NULL, provider_intent_id = COALESCE(provider_intent_id, :pi),
							  provider_charge_id = COALESCE(:charge, provider_charge_id), updated_at = :now
							WHERE id = :id""")
						.param("fee", fee).param("net", net).param("now", Timestamp.from(now)).param("avail", Timestamp.from(availableAt))
						.param("brand", intent.cardBrand()).param("last4", intent.cardLast4()).param("pi", intent.id()).param("charge", intent.chargeId())
						.param("id", p.id()).update();
					ledger.paymentSucceeded(p.id(), p.appId(), p.currency(), p.amount(), fee, net);
					Payment updated = find(p.id()).orElseThrow();
					outbox.enqueue(updated, "payment.succeeded");
					succeeded[0] = true;
					return updated;
			}
			if (!d.changes(p.status()) && !d.recordFailure()) {
				if (intent.cardLast4() != null && p.cardLast4() == null) {
					jdbc.sql("UPDATE payment SET card_brand = :b, card_last4 = :l WHERE id = :id").param("b", intent.cardBrand()).param("l", intent.cardLast4())
						.param("id", p.id()).update();
				}
				return find(p.id()).orElseThrow();
			}
			String code = d.recordFailure() ? (intent.errorCode() != null ? intent.errorCode() : "canceled".equals(intent.status()) ? "canceled" : null) : null;
			jdbc.sql("""
					UPDATE payment SET status = :s, failure_code = COALESCE(:code, failure_code), failure_message = COALESCE(:msg, failure_message),
					  card_brand = COALESCE(:brand, card_brand), card_last4 = COALESCE(:last4, card_last4), updated_at = :now WHERE id = :id""")
				.param("s", d.status()).param("code", code).param("msg", d.recordFailure() ? truncate(intent.errorMessage(), 300) : null)
				.param("brand", intent.cardBrand()).param("last4", intent.cardLast4()).param("now", Timestamp.from(now)).param("id", p.id()).update();
			Payment updated = find(p.id()).orElseThrow();
			if ("FAILED".equals(d.status()) && !"FAILED".equals(p.status())) {
				outbox.enqueue(updated, "payment.failed");
				if ("requires_payment_method".equals(intent.status())) {
					cancelAfter[0] = intent.id(); // so it can never succeed later on its own
				}
			}
			return updated;
		});
		if (cancelAfter[0] != null) {
			cancelQuietly(cancelAfter[0]);
		}
		if (succeeded[0]) {
			autoPayouts.onPaymentSucceeded(paymentId);
			return find(paymentId).orElse(result);
		}
		return result;
	}

	/** Nobody paid in time: cancel the intent (if Stripe says it succeeded meanwhile, record that instead) and fail with EXPIRED. */
	public Payment expire(UUID paymentId) {
		Payment p = find(paymentId).orElseThrow();
		if (p.providerIntentId() != null) {
			StripeGateway.Intent intent = stripe.retrievePaymentIntent(p.providerIntentId());
			if ("succeeded".equals(intent.status()) || "processing".equals(intent.status())) {
				return applyIntent(paymentId, intent, PaymentStateMachine.Source.OBSERVED);
			}
			try {
				stripe.cancelPaymentIntent(p.providerIntentId());
			}
			catch (StripeFailure e) {
				// may have just succeeded: read again and let Stripe decide
				StripeGateway.Intent again = stripe.retrievePaymentIntent(p.providerIntentId());
				if ("succeeded".equals(again.status()) || "processing".equals(again.status())) {
					return applyIntent(paymentId, again, PaymentStateMachine.Source.OBSERVED);
				}
				if (e.temporary()) {
					throw e;
				}
			}
		}
		return tx.execute(st -> {
			Payment locked = lock(paymentId);
			if (!Set.of("CREATED", "REQUIRES_ACTION").contains(locked.status())) {
				return locked;
			}
			jdbc.sql("UPDATE payment SET status = 'EXPIRED', failure_code = COALESCE(failure_code, 'expired'), updated_at = :now WHERE id = :id")
				.param("now", Timestamp.from(clock.instant())).param("id", paymentId).update();
			Payment updated = find(paymentId).orElseThrow();
			outbox.enqueue(updated, "payment.failed");
			return updated;
		});
	}

	private void cancelQuietly(String intentId) {
		try {
			stripe.cancelPaymentIntent(intentId);
		}
		catch (StripeFailure e) {
			log.info("could not cancel intent {}: {}", intentId, e.getMessage());
		}
	}

	// ---- reading ---------------------------------------------------------------------------------------------------------

	public Optional<Payment> find(UUID id) {
		return jdbc.sql("SELECT * FROM payment WHERE id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
	}

	public Optional<Payment> findByIntent(String intentId) {
		return jdbc.sql("SELECT * FROM payment WHERE provider_intent_id = :pi").param("pi", intentId).query((rs, n) -> map(rs)).optional();
	}

	Optional<Payment> findByIdempotency(UUID appId, String key) {
		return jdbc.sql("SELECT * FROM payment WHERE app_id = :app AND idempotency_key = :k").param("app", appId).param("k", key).query((rs, n) -> map(rs))
			.optional();
	}

	private Payment lock(UUID id) {
		return jdbc.sql("SELECT * FROM payment WHERE id = :id FOR UPDATE").param("id", id).query((rs, n) -> map(rs)).optional()
			.orElseThrow(ApiException::notFound);
	}

	/** What the mini app sees (never the user's real id). */
	public static Map<String, Object> partnerView(Payment p) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("paymentId", p.id());
		out.put("status", p.status());
		out.put("amount", p.amount());
		out.put("currency", p.currency());
		out.put("orderRef", p.orderRef());
		out.put("userAlias", p.userAlias());
		out.put("description", p.description());
		out.put("metadata", p.metadata());
		out.put("method", p.method());
		out.put("cardBrand", p.cardBrand());
		out.put("cardLast4", p.cardLast4());
		out.put("fee", p.fee());
		out.put("net", p.net());
		out.put("failureCode", p.failureCode());
		out.put("expiresAt", p.expiresAt());
		out.put("createdAt", p.createdAt());
		out.put("paidAt", p.paidAt());
		out.put("availableAt", p.availableAt());
		return out;
	}

	/** The fields of a payment.succeeded / payment.failed callback. */
	public static Map<String, Object> callbackData(Payment p) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("paymentId", p.id().toString());
		out.put("orderRef", p.orderRef());
		out.put("amount", p.amount());
		out.put("currency", p.currency());
		out.put("status", p.status());
		out.put("at", (p.paidAt() != null && "SUCCEEDED".equals(p.status()) ? p.paidAt() : p.updatedAt()).toString());
		if (p.failureCode() != null && !"SUCCEEDED".equals(p.status())) {
			out.put("failureCode", p.failureCode());
		}
		if ("SUCCEEDED".equals(p.status())) {
			out.put("fee", p.fee());
			out.put("net", p.net());
		}
		return out;
	}

	private static String truncate(String s, int max) {
		return s == null ? null : s.length() <= max ? s : s.substring(0, max);
	}

	private Payment map(ResultSet rs) throws SQLException {
		return new Payment(rs.getObject("id", UUID.class), rs.getObject("app_id", UUID.class), rs.getString("environment"), rs.getString("key_id"),
				rs.getObject("user_id", UUID.class), rs.getString("user_alias"), rs.getString("order_ref"), jsonMap(rs.getString("description")),
				jsonMap(rs.getString("metadata")), rs.getLong("amount"), rs.getString("currency"), rs.getString("method"), rs.getInt("fee_bps"),
				rs.getObject("fee", Long.class), rs.getObject("net", Long.class), rs.getString("status"), rs.getString("idempotency_key"),
				rs.getString("request_hash"), rs.getString("provider"), rs.getString("provider_intent_id"), rs.getString("card_brand"),
				rs.getString("card_last4"), rs.getString("failure_code"), rs.getString("failure_message"), ts(rs, "expires_at"), ts(rs, "paid_at"),
				ts(rs, "available_at"), ts(rs, "released_at"), ts(rs, "created_at"), ts(rs, "updated_at"));
	}

	private Map<String, Object> jsonMap(String value) {
		return value == null ? null : json.readValue(value, new TypeReference<Map<String, Object>>() {
		});
	}

	private static Instant ts(ResultSet rs, String column) throws SQLException {
		Timestamp t = rs.getTimestamp(column);
		return t == null ? null : t.toInstant();
	}

}
