package app.adera.partner.client;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import app.adera.partner.auth.StaffActor;
import app.adera.partner.common.ApiException;
import app.adera.partner.config.PartnerProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * registry-service owns the mini apps: their configuration, capability grants, reviews and catalog reports. Everything here goes
 * through its internal API (/internal/partner/**), which never returns who wrote a review or a report.
 */
@Component
public class RegistryClient {

	public record AppSummary(UUID appId, String slug, Map<String, String> name, String status, String logoUrl) {
	}

	private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() { };
	private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() { };

	private final RestClient registry;

	public RegistryClient(PartnerProperties props, RestClient.Builder builder) {
		String secret = props.internalSecret();
		this.registry = builder.clone().baseUrl(props.registryUrl()).defaultHeaders(h -> {
			if (!secret.isEmpty()) {
				h.set("X-Internal-Secret", secret);
			}
		}).build();
	}

	/** The app, or empty when registry does not know it. */
	public Optional<Map<String, Object>> app(UUID appId) {
		try {
			return Optional.ofNullable(Upstream.call("registry", () -> registry.get().uri("/internal/apps/{id}", appId).retrieve().body(MAP)));
		}
		catch (ApiException e) {
			if (e.status() == 404) {
				return Optional.empty();
			}
			throw e;
		}
	}

	public List<AppSummary> apps(Collection<UUID> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		String joined = ids.stream().map(UUID::toString).collect(Collectors.joining(","));
		List<AppSummary> list = Upstream.call("registry", () -> registry.get().uri(u -> u.path("/internal/partner/apps").queryParam("ids", joined).build())
			.retrieve().body(new ParameterizedTypeReference<List<AppSummary>>() { }));
		return list == null ? List.of() : list;
	}

	/** {detail: {app, capabilities, payment, notificationLimits, environments, keys, activitySettings}, catalog: [...]} */
	public Map<String, Object> config(UUID appId) {
		return Upstream.call("registry", () -> registry.get().uri("/internal/partner/apps/{id}", appId).retrieve().body(MAP));
	}

	public Map<String, Object> reviews(UUID appId, String beforeAt, String beforeId, int limit) {
		return Upstream.call("registry", () -> registry.get().uri(u -> page(u.path("/internal/partner/apps/{id}/reviews"), beforeAt, beforeId, limit).build(appId))
			.retrieve().body(MAP));
	}

	public List<Map<String, Object>> reports(UUID appId, String beforeAt, String beforeId, int limit) {
		return Upstream.call("registry", () -> registry.get().uri(u -> page(u.path("/internal/partner/apps/{id}/reports"), beforeAt, beforeId, limit).build(appId))
			.retrieve().body(LIST));
	}

	/** Checks a change request with the staff rules; nothing is kept. Throws the registry's own 400/404/409. */
	public void checkChange(UUID appId, String type, Map<String, Object> payload) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("type", type);
		body.put("payload", payload);
		body.put("dryRun", true);
		Upstream.call("registry", () -> registry.post().uri("/internal/partner/apps/{id}/changes", appId).contentType(MediaType.APPLICATION_JSON)
			.body(body).retrieve().toBodilessEntity());
	}

	/** Applies an approved change as the approving staff member. Registry's refusal comes back as an ApiException (4xx). */
	public void applyChange(UUID appId, String type, Map<String, Object> payload, StaffActor actor) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("type", type);
		body.put("payload", payload);
		body.put("dryRun", false);
		Map<String, Object> who = new LinkedHashMap<>();
		who.put("id", actor.id().toString());
		who.put("role", actor.role().name());
		who.put("ip", actor.ip());
		body.put("actor", who);
		Upstream.call("registry", () -> registry.post().uri("/internal/partner/apps/{id}/changes", appId).contentType(MediaType.APPLICATION_JSON)
			.body(body).retrieve().toBodilessEntity());
	}

	/** Writes to the central audit log (registry's /internal/audit). 503 audit_unavailable if it could not be written. */
	public void audit(StaffActor actor, String action, String targetType, String targetId, Map<String, Object> meta) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("actorId", actor == null ? null : actor.id().toString());
		body.put("actorRole", actor == null ? null : actor.role().name());
		body.put("action", action);
		body.put("targetType", targetType);
		body.put("targetId", targetId);
		body.put("meta", meta);
		body.put("ip", actor == null ? null : actor.ip());
		try {
			registry.post().uri("/internal/audit").contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
		}
		catch (HttpClientErrorException e) {
			throw new ApiException(503, "audit_unavailable");
		}
		catch (RuntimeException e) {
			throw new ApiException(503, "audit_unavailable");
		}
	}

	static org.springframework.web.util.UriBuilder page(org.springframework.web.util.UriBuilder u, String beforeAt, String beforeId, int limit) {
		u.queryParam("limit", limit);
		if (beforeAt != null) {
			u.queryParam("beforeAt", beforeAt).queryParam("beforeId", beforeId);
		}
		return u;
	}

}
