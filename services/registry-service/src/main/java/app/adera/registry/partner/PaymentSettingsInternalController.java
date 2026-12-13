package app.adera.registry.partner;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.registry.app.AppConfigRepository;
import app.adera.registry.app.AppService;
import app.adera.registry.app.MiniApp;
import app.adera.registry.app.MiniAppRepository;
import app.adera.registry.common.Errors;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** For payment-service (internal secret; never routed by the gateway): an app and its payment settings, read on every payment (cached 15 s there). */
@RestController
public class PaymentSettingsInternalController {

	private final MiniAppRepository apps;
	private final AppService appService;
	private final AppConfigRepository config;

	public PaymentSettingsInternalController(MiniAppRepository apps, AppService appService, AppConfigRepository config) {
		this.apps = apps;
		this.appService = appService;
		this.config = config;
	}

	/**
	 * {appId, slug, status, name, logoUrl, allowedCurrencies, allowHold, minAmountMinor, maxAmountMinor}. An app without settings answers no
	 * currency and no limits (nothing can be paid). 404 for an unknown app.
	 */
	@GetMapping("/internal/apps/{appId}/payment-settings")
	@Transactional(readOnly = true)
	public Map<String, Object> paymentSettings(@PathVariable UUID appId) {
		MiniApp app = apps.findById(appId).orElseThrow(() -> new Errors.NotFound("mini app"));
		AppConfigRepository.PaymentRow payment = config.payment(appId).orElse(null);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("appId", app.getId());
		out.put("slug", app.getSlug());
		out.put("status", app.getStatus().name());
		out.put("name", app.getName());
		out.put("logoUrl", appService.logoUrl(app));
		out.put("allowedCurrencies", payment == null ? List.of() : payment.allowedCurrencies());
		out.put("allowHold", payment != null && payment.allowHold());
		out.put("minAmountMinor", payment == null ? null : payment.minAmountMinor());
		out.put("maxAmountMinor", payment == null ? null : payment.maxAmountMinor());
		return out;
	}

}
