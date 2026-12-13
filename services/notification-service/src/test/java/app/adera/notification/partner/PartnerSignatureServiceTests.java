package app.adera.notification.partner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.notification.TestcontainersConfiguration;
import app.adera.notification.partner.auth.RegistryClient;
import app.adera.notification.partner.auth.Signatures;
import app.adera.notification.partner.auth.SigningKeyHolder;
import app.adera.notification.partner.delivery.CallbackWorker;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The internal ADERA-SIG-1 service for other Adera services (payment-service): verification runs the same checks as our own
 * /v1 filter, response signatures verify with our JWKS key, and partner callbacks join the signed retry queue exactly once per id.
 */
@SpringBootTest(properties = {
		"adera.partner.workers-enabled=false",
		"adera.partner.allow-private-callbacks=true",
		"adera.partner.internal-secret=int-secret",
		"adera.notification.dev-endpoints=true",
		"adera.notification.sms-provider=console",
		"adera.notification.email-provider=mailpit" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PartnerSignatureServiceTests {

	@Autowired MockMvc mvc;
	@Autowired JsonMapper json;
	@Autowired JdbcClient jdbc;
	@Autowired CallbackWorker callbacks;
	@Autowired SigningKeyHolder ourKey;
	@MockitoBean RegistryClient registry;

	KeyPair partner;
	UUID appId;
	String keyId;

	@BeforeEach
	void setUp() throws Exception {
		KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
		g.initialize(2048);
		partner = g.generateKeyPair();
		appId = UUID.randomUUID();
		keyId = "k_" + UUID.randomUUID().toString().substring(0, 8);
		app(true, List.of("203.0.113.0/24"), null);
	}

	void app(boolean usable, List<String> cidrs, String callbackUrl) {
		when(registry.deployment()).thenReturn("DEV");
		when(registry.key(keyId)).thenReturn(Optional.of(new RegistryClient.ParsedKey(
				new RegistryClient.KeyInfo(keyId, appId, "DEV", "RS256", "unused", true, true, "DEV"), (RSAPublicKey) partner.getPublic())));
		when(registry.context(eq(appId))).thenReturn(Optional.of(new RegistryClient.AppContext(appId, "shop", usable ? "LIVE" : "PAUSED", "DEV", usable,
				usable ? null : "app_paused", List.of("pay.request"), List.of(), cidrs, callbackUrl)));
	}

	private ResultActions internal(String path, Object body) throws Exception {
		return mvc.perform(post(path).header("X-Internal-Secret", "int-secret").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
	}

	private Map<String, Object> verifyRequest(String path, String body, long ts, String ip, String signedPath) {
		String sig = Signatures.sign(partner.getPrivate(), Signatures.canonicalRequest(String.valueOf(ts), "POST", signedPath, body.getBytes()));
		return Map.of("keyId", keyId, "timestamp", String.valueOf(ts), "signature", sig, "method", "POST", "pathAndQuery", path,
				"bodySha256", Signatures.sha256B64(body.getBytes()), "clientIp", ip);
	}

	@Test
	void aCorrectlySignedRequestIsAcceptedWithWhoIsCalling() throws Exception {
		String body = "{\"amount\":1000}";
		long now = Instant.now().getEpochSecond();
		internal("/internal/partner-signatures/verify", verifyRequest("/v1/payments", body, now, "203.0.113.9", "/v1/payments"))
			.andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(true)).andExpect(jsonPath("$.appId").value(appId.toString()))
			.andExpect(jsonPath("$.environment").value("DEV")).andExpect(jsonPath("$.capabilities[0]").value("pay.request"));
	}

	@Test
	void theSameChecksAsOurOwnFilterRefuseBadRequests() throws Exception {
		String body = "{\"amount\":1000}";
		long now = Instant.now().getEpochSecond();
		// signed for another path
		internal("/internal/partner-signatures/verify", verifyRequest("/v1/payments", body, now, "203.0.113.9", "/v1/notifications"))
			.andExpect(jsonPath("$.accepted").value(false)).andExpect(jsonPath("$.status").value(401)).andExpect(jsonPath("$.error").value("invalid_signature"));
		// body changed after signing
		Map<String, Object> tampered = new java.util.HashMap<>(verifyRequest("/v1/payments", body, now, "203.0.113.9", "/v1/payments"));
		tampered.put("bodySha256", Signatures.sha256B64("{\"amount\":1}".getBytes()));
		internal("/internal/partner-signatures/verify", tampered).andExpect(jsonPath("$.error").value("invalid_signature"));
		// stale
		internal("/internal/partner-signatures/verify", verifyRequest("/v1/payments", body, now - 3600, "203.0.113.9", "/v1/payments"))
			.andExpect(jsonPath("$.error").value("stale_timestamp"));
		// not from an allowed server address
		internal("/internal/partner-signatures/verify", verifyRequest("/v1/payments", body, now, "198.51.100.1", "/v1/payments"))
			.andExpect(jsonPath("$.status").value(403)).andExpect(jsonPath("$.error").value("ip_not_allowed"));
		// a paused app
		app(false, List.of("203.0.113.0/24"), null);
		internal("/internal/partner-signatures/verify", verifyRequest("/v1/payments", body, now, "203.0.113.9", "/v1/payments"))
			.andExpect(jsonPath("$.status").value(403)).andExpect(jsonPath("$.error").value("app_paused"));
		// unknown key
		Map<String, Object> unknown = new java.util.HashMap<>(verifyRequest("/v1/payments", body, now, "203.0.113.9", "/v1/payments"));
		unknown.put("keyId", "k_nobody");
		internal("/internal/partner-signatures/verify", unknown).andExpect(jsonPath("$.error").value("unknown_key"));
		// only /v1/ paths, and the fields must be present
		internal("/internal/partner-signatures/verify", verifyRequest("/internal/x", body, now, "203.0.113.9", "/internal/x"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.pathAndQuery").exists());
		internal("/internal/partner-signatures/verify", Map.of()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("validation_failed"));
	}

	@Test
	void onlyOtherServicesMayUseIt() throws Exception {
		mvc.perform(post("/internal/partner-signatures/verify").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
		mvc.perform(post("/internal/partner-signatures/sign-response").header("X-Internal-Secret", "x").contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/internal/partner-callbacks").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
	}

	@Test
	void aSignedResponseVerifiesWithOurPublicKeyAndIsBoundToTheRequest() throws Exception {
		byte[] responseBody = "{\"paymentId\":\"p1\"}".getBytes();
		String out = internal("/internal/partner-signatures/sign-response", Map.of("status", 201, "bodySha256", Signatures.sha256B64(responseBody),
				"requestSignature", "req-sig")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		JsonNode r = json.readTree(out);
		assertThat(r.get("keyId").asString()).isEqualTo(ourKey.keyId());
		String ts = r.get("timestamp").asString();
		assertThat(Signatures.verify(ourKey.publicKey(), Signatures.canonicalResponse(ts, 201, responseBody, "req-sig"), r.get("signature").asString())).isTrue();
		assertThat(Signatures.verify(ourKey.publicKey(), Signatures.canonicalResponse(ts, 201, responseBody, "other"), r.get("signature").asString())).isFalse();
		internal("/internal/partner-signatures/sign-response", Map.of("status", 99, "bodySha256", "abc")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.fields.status").exists()).andExpect(jsonPath("$.fields.bodySha256").exists());
	}

	@Test
	void aPaymentEventIsQueuedOnceSignedAndDelivered() throws Exception {
		String[] headers = new String[3];
		String[] body = new String[1];
		int[] calls = { 0 };
		HttpServer server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/payments", ex -> {
			calls[0]++;
			headers[0] = ex.getRequestHeaders().getFirst("X-Adera-Event");
			headers[1] = ex.getRequestHeaders().getFirst("Idempotency-Key");
			headers[2] = ex.getRequestHeaders().getFirst("X-Adera-Signature");
			body[0] = new String(ex.getRequestBody().readAllBytes());
			ex.sendResponseHeaders(200, -1);
			ex.close();
		});
		server.start();
		try {
			app(true, List.of(), "http://127.0.0.1:" + server.getAddress().getPort() + "/payments");
			UUID id = UUID.randomUUID();
			Map<String, Object> event = Map.of("id", id.toString(), "appId", appId.toString(), "event", "payment.succeeded",
					"data", Map.of("paymentId", "p1", "orderRef", "o-1", "amount", 1000, "currency", "USD", "status", "SUCCEEDED", "at", "2026-12-14T10:00:00Z"));
			internal("/internal/partner-callbacks", event).andExpect(status().isAccepted()).andExpect(jsonPath("$.queued").value(true));
			internal("/internal/partner-callbacks", event).andExpect(status().isAccepted()).andExpect(jsonPath("$.duplicate").value(true));
			assertThat(jdbc.sql("SELECT count(*) FROM callback WHERE id = :id").param("id", id).query(Long.class).single()).isEqualTo(1);
			callbacks.runOnce();
			assertThat(calls[0]).isEqualTo(1);
			assertThat(headers[0]).isEqualTo("payment.succeeded");
			assertThat(headers[1]).isEqualTo(id.toString());
			assertThat(headers[2]).isNotBlank();
			JsonNode payload = json.readTree(body[0]);
			assertThat(payload.get("event").asString()).isEqualTo("payment.succeeded");
			assertThat(payload.get("paymentId").asString()).isEqualTo("p1");
			assertThat(payload.get("environment").asString()).isEqualTo("DEV");
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void paymentEventsAreValidatedAndSkippedWithoutACallbackUrl() throws Exception {
		app(true, List.of(), null);
		internal("/internal/partner-callbacks", Map.of("id", UUID.randomUUID().toString(), "appId", appId.toString(), "event", "payment.failed", "data", Map.of("paymentId", "p")))
			.andExpect(status().isOk()).andExpect(jsonPath("$.queued").value(false)).andExpect(jsonPath("$.reason").value("no_callback_url"));
		internal("/internal/partner-callbacks", Map.of("id", "nope", "appId", appId.toString(), "event", "user.exploded", "data", Map.of("event", "x")))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.id").exists()).andExpect(jsonPath("$.fields.event").exists())
			.andExpect(jsonPath("$.fields.data").exists());
	}

}
