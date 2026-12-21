package app.adera.user.auth;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.user.config.UserProperties;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/** Talks to Ory Kratos from inside the Docker network: session check, identity lookup, logout. */
@Component
public class KratosClient {

	/** Who a valid session belongs to. Email/phone are only filled by {@link #identity(UUID)}. */
	public record Identity(UUID id, String email, String phone) {
	}

	/** One place a person is signed in. Times are ISO-8601 text as Kratos gives them. */
	public record SessionInfo(String id, UUID identityId, boolean active, String authenticatedAt, String expiresAt, String aal,
			List<String> methods, List<SessionDevice> devices) {
	}

	/** What Kratos saw of the device that signed in (it records the IP and user agent of the login request). */
	public record SessionDevice(String ipAddress, String userAgent, String location) {
	}

	/** Kratos could not be reached or answered with a server error: not the same as "invalid session". */
	public static class KratosUnavailableException extends RuntimeException {

		public KratosUnavailableException(String message, Throwable cause) {
			super(message, cause);
		}

	}

	private final RestClient publicApi;
	private final RestClient adminApi;

	public KratosClient(UserProperties props, RestClient.Builder builder) {
		// RestClient.Builder is prototype-scoped, but Spring injects one instance here: clone before customising.
		this.publicApi = builder.clone().baseUrl(props.kratos().publicUrl()).build();
		this.adminApi = builder.clone().baseUrl(props.kratos().adminUrl()).build();
	}

	/**
	 * @param authorization the caller's {@code Authorization: Bearer <session token>} header, or null
	 * @param cookie the caller's {@code Cookie} header, or null
	 * @return the identity id if the session is valid and active
	 */
	public Optional<UUID> whoami(String authorization, String cookie) {
		try {
			JsonNode session = publicApi.get()
				.uri("/sessions/whoami")
				.headers(h -> {
					if (authorization != null) {
						h.set("Authorization", authorization);
					}
					if (cookie != null) {
						h.set("Cookie", cookie);
					}
				})
				.exchange((request, response) -> {
					HttpStatusCode status = response.getStatusCode();
					if (status.value() == 401 || status.value() == 403) {
						return null;
					}
					if (!status.is2xxSuccessful()) {
						throw new KratosUnavailableException("whoami answered " + status.value(), null);
					}
					return response.bodyTo(JsonNode.class);
				});
			if (session == null || !session.path("active").asBoolean(false)) {
				return Optional.empty();
			}
			return Optional.of(UUID.fromString(session.path("identity").path("id").asString("")));
		}
		catch (RestClientException | IllegalArgumentException e) {
			throw new KratosUnavailableException("cannot reach Kratos", e);
		}
	}

	/** The session behind this bearer token (with its id and expiry), or empty when the token is not a valid session. */
	public Optional<SessionInfo> currentSession(String authorization) {
		try {
			JsonNode session = publicApi.get().uri("/sessions/whoami").header("Authorization", authorization)
				.exchange((request, response) -> {
					HttpStatusCode status = response.getStatusCode();
					if (status.value() == 401 || status.value() == 403) {
						return null;
					}
					if (!status.is2xxSuccessful()) {
						throw new KratosUnavailableException("whoami answered " + status.value(), null);
					}
					return response.bodyTo(JsonNode.class);
				});
			SessionInfo info = session == null ? null : sessionInfo(session);
			return info == null || !info.active() ? Optional.empty() : Optional.of(info);
		}
		catch (RestClientException e) {
			throw new KratosUnavailableException("cannot reach Kratos", e);
		}
	}

	/** The person's active sessions, newest sign-in first is NOT guaranteed (Kratos' order). */
	public List<SessionInfo> activeSessions(UUID identityId) {
		try {
			JsonNode list = adminApi.get().uri(u -> u.path("/admin/identities/{id}/sessions").queryParam("active", "true")
				.queryParam("page_size", "250").build(identityId)).exchange((request, response) -> {
					if (response.getStatusCode().value() == 404) {
						return null;
					}
					if (!response.getStatusCode().is2xxSuccessful()) {
						throw new KratosUnavailableException("session list answered " + response.getStatusCode().value(), null);
					}
					return response.bodyTo(JsonNode.class);
				});
			List<SessionInfo> out = new ArrayList<>();
			if (list != null && list.isArray()) {
				for (JsonNode n : list) {
					SessionInfo info = sessionInfo(n);
					if (info != null && info.active()) {
						out.add(info);
					}
				}
			}
			return out;
		}
		catch (RestClientException e) {
			throw new KratosUnavailableException("cannot reach Kratos admin", e);
		}
	}

	/**
	 * Asks Kratos to extend the session to a full lifespan from now. Kratos only does it once the session is older than
	 * {@code session.earliest_possible_extend} allows; before that it is a no-op. Returns the session as it is afterwards.
	 */
	public Optional<SessionInfo> extendSession(String sessionId) {
		try {
			adminApi.patch().uri("/admin/sessions/{id}/extend", sessionId).exchange((request, response) -> {
				int status = response.getStatusCode().value();
				if (status == 404 || status == 400) {
					return null;
				}
				if (!response.getStatusCode().is2xxSuccessful()) {
					throw new KratosUnavailableException("session extend answered " + status, null);
				}
				return null;
			});
			JsonNode session = adminApi.get().uri(u -> u.path("/admin/sessions/{id}").queryParam("expand", "devices").build(sessionId))
				.exchange((request, response) -> {
					if (response.getStatusCode().value() == 404) {
						return null;
					}
					if (!response.getStatusCode().is2xxSuccessful()) {
						throw new KratosUnavailableException("session read answered " + response.getStatusCode().value(), null);
					}
					return response.bodyTo(JsonNode.class);
				});
			return Optional.ofNullable(session == null ? null : sessionInfo(session));
		}
		catch (RestClientException e) {
			throw new KratosUnavailableException("cannot reach Kratos admin", e);
		}
	}

	/** Ends one session (that device is signed out). An unknown session counts as ended. */
	public void revokeSession(String sessionId) {
		try {
			adminApi.delete().uri("/admin/sessions/{id}", sessionId).exchange((request, response) -> {
				if (response.getStatusCode().is5xxServerError()) {
					throw new KratosUnavailableException("session revoke answered " + response.getStatusCode().value(), null);
				}
				return null;
			});
		}
		catch (RestClientException e) {
			throw new KratosUnavailableException("cannot reach Kratos admin", e);
		}
	}

	static SessionInfo sessionInfo(JsonNode s) {
		String id = s.path("id").asString("");
		if (id.isBlank()) {
			return null;
		}
		UUID identity = null;
		try {
			identity = UUID.fromString(s.path("identity").path("id").asString(""));
		}
		catch (IllegalArgumentException e) {
			// the admin list can leave out the identity; the caller knows whose sessions it asked for
		}
		List<String> methods = new ArrayList<>();
		for (JsonNode m : s.path("authentication_methods")) {
			String method = m.path("method").asString("");
			if (!method.isBlank() && !methods.contains(method)) {
				methods.add(method);
			}
		}
		List<SessionDevice> devices = new ArrayList<>();
		for (JsonNode d : s.path("devices")) {
			devices.add(new SessionDevice(blankToNull(d.path("ip_address").asString("")), blankToNull(d.path("user_agent").asString("")),
					blankToNull(d.path("location").asString(""))));
		}
		return new SessionInfo(id, identity, s.path("active").asBoolean(false), blankToNull(s.path("authenticated_at").asString("")),
				blankToNull(s.path("expires_at").asString("")), blankToNull(s.path("authenticator_assurance_level").asString("")),
				methods, devices);
	}

	/** Reads the trusted copy of an identity's email/phone from Kratos' admin API (internal network only). */
	public Optional<Identity> identity(UUID id) {
		try {
			JsonNode identity = adminApi.get().uri("/admin/identities/{id}", id).exchange((request, response) -> {
				if (response.getStatusCode().value() == 404) {
					return null;
				}
				if (!response.getStatusCode().is2xxSuccessful()) {
					throw new KratosUnavailableException("identity lookup answered " + response.getStatusCode().value(), null);
				}
				return response.bodyTo(JsonNode.class);
			});
			if (identity == null) {
				return Optional.empty();
			}
			JsonNode traits = identity.path("traits");
			return Optional.of(new Identity(id, blankToNull(traits.path("email").asString("")),
					blankToNull(traits.path("phone_number").asString(""))));
		}
		catch (RestClientException e) {
			throw new KratosUnavailableException("cannot reach Kratos admin", e);
		}
	}

	/** Revokes the session behind this token. A token that is already invalid counts as logged out. */
	public void logout(String sessionToken) {
		try {
			publicApi.method(HttpMethod.DELETE)
				.uri("/self-service/logout/api")
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("session_token", sessionToken))
				.exchange((request, response) -> {
					if (response.getStatusCode().is5xxServerError()) {
						throw new KratosUnavailableException("logout answered " + response.getStatusCode().value(), null);
					}
					return null;
				});
		}
		catch (RestClientException e) {
			throw new KratosUnavailableException("cannot reach Kratos", e);
		}
	}

	/** Signs the person out everywhere (their sessions stop working). Best effort: a failure is logged, not thrown. */
	public void revokeSessions(UUID id) {
		try {
			adminApi.delete().uri("/admin/identities/{id}/sessions", id).retrieve().toBodilessEntity();
		}
		catch (RuntimeException e) {
			org.slf4j.LoggerFactory.getLogger(KratosClient.class).warn("could not revoke Kratos sessions of {}: {}", id, e.getMessage());
		}
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s;
	}

}
