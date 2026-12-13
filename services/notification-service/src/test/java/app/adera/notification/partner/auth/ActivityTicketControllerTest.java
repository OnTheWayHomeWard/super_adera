package app.adera.notification.partner.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.notification.partner.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The activity ticket signer, without Spring: what a partner gets and checks (docs section 17). */
class ActivityTicketControllerTest {

	JsonMapper json = JsonMapper.builder().build();
	KeyPair keys;
	ActivityTicketController controller;
	UUID appId = UUID.randomUUID();

	@BeforeEach
	void setUp() throws Exception {
		KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
		g.initialize(2048);
		keys = g.generateKeyPair();
		SigningKeyHolder holder = new SigningKeyHolder("adera-sig-test", keys.getPrivate(), (RSAPublicKey) keys.getPublic());
		controller = new ActivityTicketController(new AderaJwt(holder, json));
	}

	private Map<String, Object> ticket(UUID app, String alias) {
		return Map.of("appId", app.toString(), "alias", alias, "lang", "am",
				"lim", Map.of("types", List.of("yes_no", "dropdown"), "maxCards", 3, "maxHours", 24, "maxCardBytes", 4096));
	}

	private JsonNode part(String jwt, int i) {
		return json.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[i]));
	}

	@Test
	@SuppressWarnings("unchecked")
	void aTicketIsAnRs256JwtWithExactlyTheAgreedClaims() throws Exception {
		Map<String, Object> res = controller.sign(Map.of("tickets", List.of(ticket(appId, "u_p_abc123"))));
		List<Map<String, Object>> tickets = (List<Map<String, Object>>) res.get("tickets");
		assertThat(tickets).hasSize(1);
		assertThat(tickets.get(0).get("appId")).isEqualTo(appId.toString());
		String jwt = (String) tickets.get(0).get("token");

		JsonNode header = part(jwt, 0);
		assertThat(header.get("alg").asString()).isEqualTo("RS256");
		assertThat(header.get("kid").asString()).isEqualTo("adera-sig-test");

		JsonNode claims = part(jwt, 1);
		List<String> names = new ArrayList<>(claims.propertyNames());
		assertThat(names).containsExactly("iss", "aud", "sub", "scope", "lang", "lim", "iat", "exp", "jti");
		assertThat(claims.get("iss").asString()).isEqualTo("adera");
		assertThat(claims.get("aud").asString()).isEqualTo(appId.toString());
		assertThat(claims.get("sub").asString()).isEqualTo("u_p_abc123");
		assertThat(claims.get("scope").asString()).isEqualTo("activity");
		assertThat(claims.get("lang").asString()).isEqualTo("am");
		assertThat(claims.get("lim").get("types").get(1).asString()).isEqualTo("dropdown");
		assertThat(claims.get("lim").get("maxCards").asInt()).isEqualTo(3);
		assertThat(claims.get("lim").get("maxCardBytes").asInt()).isEqualTo(4096);
		assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isEqualTo(600);
		assertThat(Instant.parse((String) tickets.get(0).get("expiresAt")).getEpochSecond()).isEqualTo(claims.get("exp").asLong());

		// the signature verifies with the public key, as a partner checks it
		String[] parts = jwt.split("\\.");
		Signature verifier = Signature.getInstance("SHA256withRSA");
		verifier.initVerify(keys.getPublic());
		verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
		assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
	}

	@Test
	@SuppressWarnings("unchecked")
	void manyTicketsInOneCallComeBackInOrder() {
		UUID other = UUID.randomUUID();
		Map<String, Object> res = controller.sign(Map.of("tickets", List.of(ticket(appId, "u_p_one"), ticket(other, "u_p_two"))));
		List<Map<String, Object>> tickets = (List<Map<String, Object>>) res.get("tickets");
		assertThat(tickets).extracting(t -> t.get("appId")).containsExactly(appId.toString(), other.toString());
		assertThat(part((String) tickets.get(1).get("token"), 1).get("sub").asString()).isEqualTo("u_p_two");
	}

	@Test
	void badInputIsRefusedPerField() {
		Map<String, Object> bad = Map.of("appId", "nope", "alias", "user-1", "lang", "fr",
				"lim", Map.of("types", List.of("poll"), "maxCards", 0, "maxHours", 24, "maxCardBytes", 4096));
		assertThatThrownBy(() -> controller.sign(Map.of("tickets", List.of(bad)))).isInstanceOfSatisfying(ApiException.class, e -> {
			assertThat(e.status()).isEqualTo(400);
			@SuppressWarnings("unchecked")
			Map<String, String> fields = (Map<String, String>) e.details().get("fields");
			assertThat(fields).containsKeys("tickets[0].appId", "tickets[0].alias", "tickets[0].lang", "tickets[0].lim.types", "tickets[0].lim.maxCards");
		});
		List<Object> tooMany = new ArrayList<>();
		for (int i = 0; i < 51; i++) {
			tooMany.add(ticket(appId, "u_p_x" + i));
		}
		assertThatThrownBy(() -> controller.sign(Map.of("tickets", tooMany))).isInstanceOf(ApiException.class);
		assertThatThrownBy(() -> controller.sign(Map.of("tickets", List.of(ticket(appId, "u_p_a")), "extra", 1))).isInstanceOf(ApiException.class);
	}

}
