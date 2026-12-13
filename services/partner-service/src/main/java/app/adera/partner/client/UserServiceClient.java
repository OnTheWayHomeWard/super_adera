package app.adera.partner.client;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.config.PartnerProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** user-service owns the users: counts, the app's pseudonymous ids with consent choices, and activity reports, never a person. */
@Component
public class UserServiceClient {

	private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() { };
	private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() { };

	private final RestClient users;

	public UserServiceClient(PartnerProperties props, RestClient.Builder builder) {
		String secret = props.internalSecret();
		this.users = builder.clone().baseUrl(props.userServiceUrl()).defaultHeaders(h -> {
			if (!secret.isEmpty()) {
				h.set("X-Internal-Secret", secret);
			}
		}).build();
	}

	public Map<String, Object> stats(UUID appId) {
		return Upstream.call("user_service", () -> users.get().uri("/internal/partner/apps/{id}/users/stats", appId).retrieve().body(MAP));
	}

	public List<Map<String, Object>> users(UUID appId, String beforeAt, String beforeId, int limit) {
		return Upstream.call("user_service", () -> users.get()
			.uri(u -> RegistryClient.page(u.path("/internal/partner/apps/{id}/users"), beforeAt, beforeId, limit).build(appId)).retrieve().body(LIST));
	}

	public List<Map<String, Object>> activityReports(UUID appId, String beforeAt, String beforeId, int limit) {
		return Upstream.call("user_service", () -> users.get()
			.uri(u -> RegistryClient.page(u.path("/internal/partner/apps/{id}/activity-reports"), beforeAt, beforeId, limit).build(appId)).retrieve().body(LIST));
	}

}
