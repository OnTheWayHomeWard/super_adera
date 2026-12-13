package app.adera.partner.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.partner.common.ApiException;
import app.adera.partner.config.PartnerProperties;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Ory Kratos from inside the Docker network: the session check for the gateway, and the partner identities (schema {@code partner}),
 * which only this service creates, through the admin API. Partners sign in like staff: an emailed one-time code, then the
 * authenticator app (aal2). They have no password.
 */
@Component
public class KratosClient {

	public static final String SCHEMA = "partner";

	public record Session(UUID sessionId, UUID identityId, String schemaId, String aal) {

		public boolean isAal2() {
			return "aal2".equalsIgnoreCase(aal);
		}

	}

	public enum Outcome { VALID, INVALID, MFA_REQUIRED }

	public record WhoamiResult(Outcome outcome, Session session) {
	}

	public record SessionInfo(UUID id, boolean active, String aal, Instant authenticatedAt, Instant expiresAt, String ipAddress, String userAgent) {
	}

	private final RestClient publicApi;
	private final RestClient adminApi;

	public KratosClient(PartnerProperties props, RestClient.Builder builder) {
		this.publicApi = builder.clone().baseUrl(props.kratos().publicUrl()).build();
		this.adminApi = builder.clone().baseUrl(props.kratos().adminUrl()).build();
	}

	/** 401 = no or invalid session; 403 = the identity has an authenticator app but this session has not done that step yet. */
	public WhoamiResult whoami(String authorization, String cookie) {
		if ((authorization == null || authorization.isBlank()) && (cookie == null || cookie.isBlank())) {
			return new WhoamiResult(Outcome.INVALID, null);
		}
		try {
			return publicApi.get().uri("/sessions/whoami").headers(h -> {
				if (authorization != null && !authorization.isBlank()) {
					h.set("Authorization", authorization);
				}
				if (cookie != null && !cookie.isBlank()) {
					h.set("Cookie", cookie);
				}
			}).exchange((req, res) -> {
				int status = res.getStatusCode().value();
				if (status == 401) {
					return new WhoamiResult(Outcome.INVALID, null);
				}
				if (status == 403) {
					return new WhoamiResult(Outcome.MFA_REQUIRED, null);
				}
				if (!res.getStatusCode().is2xxSuccessful()) {
					throw unavailable(null);
				}
				JsonNode s = res.bodyTo(JsonNode.class);
				if (s == null || !s.path("active").asBoolean(false)) {
					return new WhoamiResult(Outcome.INVALID, null);
				}
				JsonNode identity = s.path("identity");
				return new WhoamiResult(Outcome.VALID, new Session(UUID.fromString(s.path("id").asString("")), UUID.fromString(identity.path("id").asString("")),
						identity.path("schema_id").asString(""), s.path("authenticator_assurance_level").asString("aal1")));
			});
		}
		catch (RestClientException | IllegalArgumentException e) {
			throw unavailable(e);
		}
	}

	/** Creates the person's identity; 409 email_taken when any Kratos identity (staff, partner) already signs in with this email. */
	public UUID createIdentity(String email, String name, String phone) {
		Map<String, Object> traits = traits(email, name, phone);
		try {
			JsonNode created = adminApi.post().uri("/admin/identities").contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("schema_id", SCHEMA, "state", "active", "traits", traits))
				.retrieve().body(JsonNode.class);
			return UUID.fromString(created.path("id").asString(""));
		}
		catch (HttpClientErrorException.Conflict e) {
			throw new ApiException(409, "email_taken", Map.of("email", "this email address already has an Adera sign-in (staff or partner)"));
		}
		catch (HttpClientErrorException.BadRequest e) {
			throw ApiException.validation("email", "Kratos refused it: " + e.getResponseBodyAsString().replaceAll("\\s+", " ").substring(0, Math.min(200, e.getResponseBodyAsString().length())));
		}
		catch (RestClientException | IllegalArgumentException e) {
			throw unavailable(e);
		}
	}

	public Optional<UUID> findByEmail(String email) {
		try {
			JsonNode list = adminApi.get().uri(u -> u.path("/admin/identities").queryParam("credentials_identifier", email).build())
				.retrieve().body(JsonNode.class);
			if (list == null || !list.isArray() || list.isEmpty()) {
				return Optional.empty();
			}
			return Optional.of(UUID.fromString(list.get(0).path("id").asString("")));
		}
		catch (RestClientException | IllegalArgumentException e) {
			throw unavailable(e);
		}
	}

	/** Replaces the traits (email stays as it is: it is the sign-in identifier). */
	public void updateTraits(UUID identityId, String email, String name, String phone) {
		try {
			adminApi.patch().uri("/admin/identities/{id}", identityId).contentType(MediaType.APPLICATION_JSON)
				.body(List.of(Map.of("op", "replace", "path", "/traits", "value", traits(email, name, phone))))
				.retrieve().toBodilessEntity();
		}
		catch (HttpClientErrorException.NotFound e) {
			// identity already gone: nothing to update
		}
		catch (RestClientException e) {
			throw unavailable(e);
		}
	}

	/** Signs the person out everywhere. Kratos answers 404 when there is no session: nothing to revoke. */
	public void revokeSessions(UUID identityId) {
		try {
			adminApi.method(HttpMethod.DELETE).uri("/admin/identities/{id}/sessions", identityId).retrieve().toBodilessEntity();
		}
		catch (HttpClientErrorException.NotFound e) {
			// no sessions
		}
		catch (RestClientException e) {
			throw unavailable(e);
		}
	}

	/** Removes the identity (and with it every session), so the address can be invited again later. */
	public void deleteIdentity(UUID identityId) {
		try {
			adminApi.method(HttpMethod.DELETE).uri("/admin/identities/{id}", identityId).retrieve().toBodilessEntity();
		}
		catch (HttpClientErrorException.NotFound e) {
			// already gone
		}
		catch (RestClientException e) {
			throw unavailable(e);
		}
	}

	public List<SessionInfo> sessions(UUID identityId) {
		try {
			JsonNode list = adminApi.get().uri(u -> u.path("/admin/identities/{id}/sessions").queryParam("active", "true").build(identityId))
				.retrieve().body(JsonNode.class);
			List<SessionInfo> out = new ArrayList<>();
			if (list != null && list.isArray()) {
				for (JsonNode s : list) {
					JsonNode device = s.path("devices").path(0);
					out.add(new SessionInfo(UUID.fromString(s.path("id").asString("")), s.path("active").asBoolean(false),
							s.path("authenticator_assurance_level").asString(null), instant(s.path("authenticated_at")), instant(s.path("expires_at")),
							device.path("ip_address").asString(null), device.path("user_agent").asString(null)));
				}
			}
			return out;
		}
		catch (HttpClientErrorException.NotFound e) {
			return List.of();
		}
		catch (RestClientException | IllegalArgumentException e) {
			throw unavailable(e);
		}
	}

	public void revokeSession(UUID sessionId) {
		try {
			adminApi.method(HttpMethod.DELETE).uri("/admin/sessions/{id}", sessionId).retrieve().toBodilessEntity();
		}
		catch (HttpClientErrorException.NotFound e) {
			// already gone
		}
		catch (RestClientException e) {
			throw unavailable(e);
		}
	}

	private static Map<String, Object> traits(String email, String name, String phone) {
		Map<String, Object> traits = new LinkedHashMap<>();
		traits.put("email", email);
		traits.put("name", name);
		if (phone != null && !phone.isBlank()) {
			traits.put("phone", phone);
		}
		return traits;
	}

	private static Instant instant(JsonNode node) {
		try {
			return node.isMissingNode() || node.isNull() ? null : Instant.parse(node.asString());
		}
		catch (RuntimeException e) {
			return null;
		}
	}

	private static ApiException unavailable(Throwable cause) {
		return new ApiException(503, "identity_service_unavailable");
	}

}
