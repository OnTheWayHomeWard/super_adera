package app.adera.registry.partner;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.adera.registry.activity.ActivitySettingsService;
import app.adera.registry.app.AppConfigService;
import app.adera.registry.app.AppService;
import app.adera.registry.app.MiniAppRepository;
import app.adera.registry.audit.Actor;
import app.adera.registry.common.Environment;
import app.adera.registry.common.Errors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Change requests from the partner portal (partner-service), applied with the SAME service methods and rules the staff endpoints use,
 * so a request can never set something staff could not set by hand. Two uses:
 * <ul>
 * <li>check ({@code dryRun}): when a partner files a request, the change is made inside a transaction that is always rolled back,
 * so every rule (field formats, purpose sentences, LIVE needs a logo...) answers exactly as it would for staff;</li>
 * <li>apply: when staff approve the request; the audit entries name the approving staff member.</li>
 * </ul>
 * Payload per type: CAPABILITY_GRANT {capability, purpose}, CAPABILITY_REVOKE {capability}, NOTIFICATION_LIMITS {channel, + the limit
 * fields}, ACTIVITY_SETTINGS {the activity settings fields; never the kill switch}, PAYMENT_SETTINGS {allowedCurrencies, minAmountMinor,
 * maxAmountMinor}, APP_URLS {entryUrl, allowedOrigins, callbackUrl, environment}, APP_IPS {allowedIps, environment},
 * LISTING {name, description, category or categories}, STATUS {target: LIVE | PAUSED}. {@code environment} (DEV | PROD) defaults to
 * this deployment's.
 */
@Service
public class PartnerChangeService {

	public static final Set<String> TYPES = Set.of("CAPABILITY_GRANT", "CAPABILITY_REVOKE", "NOTIFICATION_LIMITS", "ACTIVITY_SETTINGS",
			"PAYMENT_SETTINGS", "APP_URLS", "APP_IPS", "LISTING", "STATUS");

	private final AppService apps;
	private final AppConfigService config;
	private final ActivitySettingsService activities;
	private final MiniAppRepository appRepository;
	private final TransactionTemplate tx;
	private final Environment deployment;

	public PartnerChangeService(AppService apps, AppConfigService config, ActivitySettingsService activities, MiniAppRepository appRepository,
			PlatformTransactionManager txManager, Environment deployment) {
		this.apps = apps;
		this.config = config;
		this.activities = activities;
		this.appRepository = appRepository;
		this.tx = new TransactionTemplate(txManager);
		this.deployment = deployment;
	}

	/** Checks the change (nothing is kept). Throws the same errors the staff endpoints throw. */
	public void check(UUID appId, String type, Map<String, Object> payload) {
		tx.executeWithoutResult(status -> {
			run(appId, type, payload, null);
			status.setRollbackOnly();
		});
	}

	/** Makes the change, as done by this staff member. */
	public void apply(UUID appId, String type, Map<String, Object> payload, Actor actor) {
		tx.executeWithoutResult(status -> run(appId, type, payload, actor));
	}

	private void run(UUID appId, String rawType, Map<String, Object> rawPayload, Actor actor) {
		if (!appRepository.existsById(appId)) {
			throw new Errors.NotFound("mini app");
		}
		String type = rawType == null ? "" : rawType.toUpperCase(Locale.ROOT);
		if (!TYPES.contains(type)) {
			throw new Errors.ValidationFailed("type", "must be one of " + String.join(", ", TYPES.stream().sorted().toList()));
		}
		Map<String, Object> payload = rawPayload == null ? Map.of() : rawPayload;
		switch (type) {
			case "CAPABILITY_GRANT" -> {
				only(payload, "capability", "purpose");
				Map<String, Object> body = new LinkedHashMap<>();
				body.put("state", "GRANTED");
				if (payload.containsKey("purpose")) {
					body.put("purpose", payload.get("purpose"));
				}
				config.setCapability(appId, capability(payload), body, actor);
			}
			case "CAPABILITY_REVOKE" -> {
				only(payload, "capability");
				config.setCapability(appId, capability(payload), Map.of("state", "DENIED"), actor);
			}
			case "NOTIFICATION_LIMITS" -> {
				if (!(payload.get("channel") instanceof String channel) || channel.isBlank()) {
					throw new Errors.ValidationFailed("channel", "required: SMS, EMAIL or IN_APP");
				}
				Map<String, Object> body = new LinkedHashMap<>(payload);
				body.remove("channel");
				config.setLimit(appId, channel, body, actor);
			}
			case "ACTIVITY_SETTINGS" -> activities.set(appId, payload, actor);
			case "PAYMENT_SETTINGS" -> {
				only(payload, "allowedCurrencies", "minAmountMinor", "maxAmountMinor");
				config.setPayment(appId, payload, actor);
			}
			case "APP_URLS" -> {
				only(payload, "entryUrl", "allowedOrigins", "callbackUrl", "environment");
				if (!payload.containsKey("entryUrl") && !payload.containsKey("allowedOrigins") && !payload.containsKey("callbackUrl")) {
					throw new Errors.ValidationFailed("payload", "give at least one of entryUrl, allowedOrigins, callbackUrl");
				}
				Map<String, Object> appFields = new LinkedHashMap<>();
				for (String k : List.of("entryUrl", "allowedOrigins")) {
					if (payload.containsKey(k)) {
						appFields.put(k, payload.get(k));
					}
				}
				if (!appFields.isEmpty()) {
					apps.update(appId, appFields, actor);
				}
				if (payload.containsKey("callbackUrl")) {
					Map<String, Object> body = new LinkedHashMap<>();
					body.put("callbackUrl", payload.get("callbackUrl"));
					config.setEnvironment(appId, environment(payload), body, actor);
				}
			}
			case "APP_IPS" -> {
				only(payload, "allowedIps", "environment");
				if (!payload.containsKey("allowedIps")) {
					throw new Errors.ValidationFailed("allowedIps", "required: a list of IPs or ranges, e.g. [\"203.0.113.10\", \"198.51.100.0/24\"]");
				}
				Map<String, Object> body = new LinkedHashMap<>();
				body.put("allowedCidrs", payload.get("allowedIps"));
				config.setEnvironment(appId, environment(payload), body, actor);
			}
			case "LISTING" -> {
				only(payload, "name", "description", "category", "categories");
				Map<String, Object> body = new LinkedHashMap<>();
				for (String k : List.of("name", "description", "categories")) {
					if (payload.containsKey(k)) {
						body.put(k, payload.get(k));
					}
				}
				if (payload.containsKey("category")) {
					if (payload.containsKey("categories")) {
						throw new Errors.ValidationFailed("category", "send either category or categories, not both");
					}
					Object c = payload.get("category");
					body.put("categories", c == null ? List.of() : List.of(c));
				}
				if (body.isEmpty()) {
					throw new Errors.ValidationFailed("payload", "give at least one of name, description, category");
				}
				apps.update(appId, body, actor);
			}
			case "STATUS" -> {
				only(payload, "target");
				String target = String.valueOf(payload.get("target")).toUpperCase(Locale.ROOT);
				if (!target.equals("LIVE") && !target.equals("PAUSED")) {
					throw new Errors.ValidationFailed("target", "must be LIVE or PAUSED");
				}
				apps.setStatus(appId, target, actor);
			}
			default -> throw new IllegalStateException(type);
		}
	}

	private String environment(Map<String, Object> payload) {
		Object env = payload.get("environment");
		if (env == null) {
			return deployment.name();
		}
		if (!(env instanceof String s) || !(s.equalsIgnoreCase("DEV") || s.equalsIgnoreCase("PROD"))) {
			throw new Errors.ValidationFailed("environment", "must be DEV or PROD (default: " + deployment.name() + ")");
		}
		return s.toUpperCase(Locale.ROOT);
	}

	private static String capability(Map<String, Object> payload) {
		if (!(payload.get("capability") instanceof String c) || c.isBlank()) {
			throw new Errors.ValidationFailed("capability", "required: a capability key such as notify.sms");
		}
		return c.trim();
	}

	private static void only(Map<String, Object> payload, String... allowed) {
		Set<String> ok = Set.of(allowed);
		Map<String, String> errors = new LinkedHashMap<>();
		for (String k : payload.keySet()) {
			if (!ok.contains(k)) {
				errors.put(k, "unknown field");
			}
		}
		if (!errors.isEmpty()) {
			throw new Errors.ValidationFailed(errors);
		}
	}

}
