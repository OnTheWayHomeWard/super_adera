package app.adera.user.activity;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.user.admin.ApiException;
import app.adera.user.config.UserProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Asks notification-service (the one holder of the Adera signing key, like for launch tokens: see LaunchSigner) for activity tickets,
 * all of one user's sources in ONE call. user-service decides who gets a ticket for which app and with which limits; the signer only
 * signs. Reachable only with the internal secret.
 */
@Component
public class ActivityTicketClient {

	/** What to sign for one app: the user's pseudonymous id there, the user's language and the app's limits ({types, maxCards, maxHours, maxCardBytes}). */
	public record Request(UUID appId, String alias, String lang, Map<String, Object> lim) {
	}

	public record Ticket(UUID appId, String token, Instant expiresAt) {
	}

	private record Answer(List<Ticket> tickets) {
	}

	private final RestClient client;
	private final String internalSecret;

	public ActivityTicketClient(UserProperties props, RestClient.Builder builder) {
		java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(Duration.ofSeconds(4));
		this.client = builder.clone().baseUrl(props.notification().url()).requestFactory(factory).build();
		this.internalSecret = props.internalSecret();
	}

	/**
	 * @return one ticket per request, in the same order
	 * @throws ApiException 503 service_unavailable when the signer cannot answer
	 */
	public List<Ticket> sign(List<Request> requests) {
		if (requests.isEmpty()) {
			return List.of();
		}
		List<Map<String, Object>> tickets = new ArrayList<>();
		for (Request r : requests) {
			Map<String, Object> t = new LinkedHashMap<>();
			t.put("appId", r.appId());
			t.put("alias", r.alias());
			t.put("lang", r.lang());
			t.put("lim", r.lim());
			tickets.add(t);
		}
		try {
			Answer res = client.post().uri("/internal/activity-tickets").contentType(MediaType.APPLICATION_JSON)
				.headers(h -> {
					if (!internalSecret.isEmpty()) {
						h.set("X-Internal-Secret", internalSecret);
					}
				}).body(Map.of("tickets", tickets)).retrieve().body(Answer.class);
			if (res == null || res.tickets() == null || res.tickets().size() != requests.size()) {
				throw new ApiException(503, "service_unavailable");
			}
			return res.tickets();
		}
		catch (RestClientException e) {
			throw new ApiException(503, "service_unavailable");
		}
	}

}
