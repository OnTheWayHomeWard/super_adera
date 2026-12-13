package app.adera.user.activity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import app.adera.user.admin.ApiException;
import app.adera.user.config.UserProperties;
import app.adera.user.registry.RegistryAppClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** The two internal calls of Activities against a tiny local HTTP server: registry's settings (cached) and the ticket signer. */
class ActivityClientsTest {

	private HttpServer server;
	private final AtomicInteger settingsCalls = new AtomicInteger();
	private final AtomicReference<String> signedBody = new AtomicReference<>();
	private final UUID app = UUID.randomUUID();

	private String start() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/internal/activity-settings", ex -> {
			settingsCalls.incrementAndGet();
			boolean ok = "secret".equals(ex.getRequestHeaders().getFirst("X-Internal-Secret"));
			byte[] body = (ok ? "{\"killAll\":false,\"apps\":[{\"appId\":\"" + app + "\",\"slug\":\"ride\",\"name\":{\"en\":\"Ride\"},\"logoUrl\":null,"
					+ "\"logoImageId\":null,\"status\":\"LIVE\",\"enabled\":true,\"killed\":false,\"allowedTypes\":[\"yes_no\"],\"maxCards\":3,"
					+ "\"maxHours\":24,\"minRefreshSeconds\":120,\"maxCardBytes\":4096,\"feedUrl\":\"https://r/feed\",\"answerUrl\":\"https://r/answer\","
					+ "\"activityPostGranted\":true}]}" : "{\"error\":\"unauthorized\"}").getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(ok ? 200 : 401, body.length);
			ex.getResponseBody().write(body);
			ex.close();
		});
		server.createContext("/internal/activity-tickets", ex -> {
			signedBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			byte[] body = ("{\"tickets\":[{\"appId\":\"" + app + "\",\"token\":\"h.c.s\",\"expiresAt\":\"2030-01-01T00:10:00Z\"}]}").getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, body.length);
			ex.getResponseBody().write(body);
			ex.close();
		});
		server.start();
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@AfterEach
	void stop() {
		if (server != null) {
			server.stop(0);
		}
	}

	private static UserProperties props(String url, String secret) {
		return new UserProperties("", secret, "", new UserProperties.Kratos("", ""), new UserProperties.Registry(url), new UserProperties.Notification(url),
				null, null, new UserProperties.Activity(90, 20, 15), 1000);
	}

	@Test
	void settingsAreReadWithTheSecretAndReusedForTheCacheTime() throws Exception {
		Instant[] now = { Instant.parse("2026-12-13T10:00:00Z") };
		Clock clock = new Clock() {
			public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
			public Clock withZone(java.time.ZoneId z) { return this; }
			public Instant instant() { return now[0]; }
		};
		UserProperties p = props(start(), "secret");
		ActivitySettingsCache cache = new ActivitySettingsCache(new RegistryAppClient(p, RestClient.builder(), clock), clock, p);
		RegistryAppClient.ActivitySettings s = cache.get();
		assertThat(s.killAll()).isFalse();
		assertThat(s.apps()).hasSize(1);
		assertThat(s.apps().get(0).allowedTypes()).containsExactly("yes_no");
		assertThat(s.apps().get(0).activityPostGranted()).isTrue();
		cache.get();
		assertThat(settingsCalls.get()).isEqualTo(1);
		now[0] = now[0].plusSeconds(16);
		cache.get();
		assertThat(settingsCalls.get()).isEqualTo(2);
	}

	@Test
	void aRefusedOrUnreachableRegistryIs503() throws Exception {
		UserProperties wrong = props(start(), "wrong");
		assertThatThrownBy(() -> new RegistryAppClient(wrong, RestClient.builder(), Clock.systemUTC()).activitySettings())
			.isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(503));
		UserProperties down = props("http://127.0.0.1:1", "secret");
		assertThatThrownBy(() -> new ActivityTicketClient(down, RestClient.builder())
			.sign(List.of(new ActivityTicketClient.Request(app, "u_p_x", "en", Map.of())))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(503));
	}

	@Test
	void allTicketsAreAskedForInOneCall() throws Exception {
		ActivityTicketClient client = new ActivityTicketClient(props(start(), "secret"), RestClient.builder());
		List<ActivityTicketClient.Ticket> t = client.sign(List.of(new ActivityTicketClient.Request(app, "u_p_x", "am",
				Map.of("types", List.of("yes_no"), "maxCards", 3, "maxHours", 24, "maxCardBytes", 4096))));
		assertThat(t).hasSize(1);
		assertThat(t.get(0).token()).isEqualTo("h.c.s");
		assertThat(t.get(0).expiresAt()).isEqualTo(Instant.parse("2030-01-01T00:10:00Z"));
		assertThat(signedBody.get()).contains("\"alias\":\"u_p_x\"").contains("\"lang\":\"am\"").contains("\"tickets\":[");
		assertThat(client.sign(List.of())).isEmpty();
	}

}
