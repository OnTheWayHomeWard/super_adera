package app.adera.notification.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

class InfisicalEnvironmentPostProcessorTest {

	/** Real logging is fine in tests: no need to defer. */
	private final org.springframework.boot.logging.DeferredLogFactory logFactory = java.util.function.Supplier::get;

	@Test
	void parsesTheSecretsListFromTheApiResponse() {
		Map<String, Object> out = InfisicalEnvironmentPostProcessor.parse("""
				{"secrets":[
				  {"secretKey":"TWILIO_ACCOUNT_SID","secretValue":"ACabc","version":1},
				  {"secretKey":"RESEND_FROM_NAME","secretValue":"Adera"},
				  {"secretKey":"","secretValue":"ignored"}
				],"imports":[]}""");
		assertThat(out).containsEntry("TWILIO_ACCOUNT_SID", "ACabc").containsEntry("RESEND_FROM_NAME", "Adera").hasSize(2);
	}

	@Test
	void doesNothingWithoutInfisicalSettings() {
		MockEnvironment env = new MockEnvironment();
		new InfisicalEnvironmentPostProcessor(logFactory).postProcessEnvironment(env, new SpringApplication());
		assertThat(env.getPropertySources().contains("infisical")).isFalse();
	}

	@Test
	void anUnreachableInfisicalDoesNotStopStartup() {
		MockEnvironment env = new MockEnvironment()
			.withProperty("INFISICAL_TOKEN", "t")
			.withProperty("INFISICAL_PROJECT_ID", "p")
			.withProperty("INFISICAL_DOMAIN", "http://127.0.0.1:1")
			.withProperty("INFISICAL_LOAD_ATTEMPTS", "1");
		new InfisicalEnvironmentPostProcessor(logFactory).postProcessEnvironment(env, new SpringApplication());
		assertThat(env.getPropertySources().contains("infisical")).isFalse();
	}

	@Test
	void loadedSecretsHaveLowestPriorityAndAreOverridable() {
		MockEnvironment env = new MockEnvironment().withProperty("TWILIO_ACCOUNT_SID", "from-env");
		env.getPropertySources().addLast(new org.springframework.core.env.MapPropertySource("infisical",
				Map.of("TWILIO_ACCOUNT_SID", "from-infisical", "RESEND_API_KEY", "re_x")));
		assertThat(env.getProperty("TWILIO_ACCOUNT_SID")).isEqualTo("from-env");
		assertThat(env.getProperty("RESEND_API_KEY")).isEqualTo("re_x");
	}


	@Test
	void readsTheAccessTokenFromALoginAnswer() {
		assertThat(InfisicalEnvironmentPostProcessor.parseLogin("""
				{"accessToken":"at-123","expiresIn":2592000,"tokenType":"Bearer"}""")).isEqualTo("at-123");
		org.assertj.core.api.Assertions
			.assertThatThrownBy(() -> InfisicalEnvironmentPostProcessor.parseLogin("{\"message\":\"bad\"}"))
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void universalAuthLogsInThenLoadsTheSecrets() throws Exception {
		com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer
			.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		java.util.List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
		server.createContext("/api/v1/auth/universal-auth/login", ex -> {
			String body = new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			seen.add("login " + body.contains("\"clientId\":\"cid\"") + " " + body.contains("\"clientSecret\":\"csec\""));
			reply(ex, 200, "{\"accessToken\":\"fresh-token\",\"expiresIn\":86400}");
		});
		server.createContext("/api/v4/secrets", ex -> {
			seen.add("secrets " + ex.getRequestHeaders().getFirst("Authorization"));
			reply(ex, 200, "{\"secrets\":[{\"secretKey\":\"FIREBASE_SERVICE_ACCOUNT_B64\",\"secretValue\":\"e30=\"}]}");
		});
		server.start();
		try {
			MockEnvironment env = new MockEnvironment()
				.withProperty("INFISICAL_CLIENT_ID", "cid")
				.withProperty("INFISICAL_CLIENT_SECRET", "csec")
				.withProperty("INFISICAL_TOKEN", "expired-token")
				.withProperty("INFISICAL_PROJECT_ID", "p")
				.withProperty("INFISICAL_DOMAIN", "http://127.0.0.1:" + server.getAddress().getPort())
				.withProperty("INFISICAL_LOAD_ATTEMPTS", "1");
			new InfisicalEnvironmentPostProcessor(logFactory).postProcessEnvironment(env, new SpringApplication());
			assertThat(env.getProperty("FIREBASE_SERVICE_ACCOUNT_B64")).isEqualTo("e30=");
			// universal auth wins over a (possibly expired) static token
			assertThat(seen).containsExactly("login true true", "secrets Bearer fresh-token");
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void aFailedLoginDoesNotStopStartup() {
		MockEnvironment env = new MockEnvironment()
			.withProperty("INFISICAL_CLIENT_ID", "cid")
			.withProperty("INFISICAL_CLIENT_SECRET", "csec")
			.withProperty("INFISICAL_PROJECT_ID", "p")
			.withProperty("INFISICAL_DOMAIN", "http://127.0.0.1:1")
			.withProperty("INFISICAL_LOAD_ATTEMPTS", "1");
		new InfisicalEnvironmentPostProcessor(logFactory).postProcessEnvironment(env, new SpringApplication());
		assertThat(env.getPropertySources().contains("infisical")).isFalse();
	}

	private static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws java.io.IOException {
		byte[] bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		ex.getResponseHeaders().add("Content-Type", "application/json");
		ex.sendResponseHeaders(status, bytes.length);
		ex.getResponseBody().write(bytes);
		ex.close();
	}

}
