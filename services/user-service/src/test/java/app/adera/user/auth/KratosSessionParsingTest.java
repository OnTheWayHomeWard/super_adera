package app.adera.user.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class KratosSessionParsingTest {

	@Test
	void readsTheFieldsBiometricSignInNeedsFromAKratosSession() throws Exception {
		String json = """
				{"id":"3c1f6e0a-1111-4a5b-9c2d-000000000001","active":true,
				 "expires_at":"2027-01-20T08:00:00.123Z","authenticated_at":"2026-12-21T08:00:00Z",
				 "authenticator_assurance_level":"aal1",
				 "authentication_methods":[{"method":"code","aal":"aal1","completed_at":"2026-12-21T08:00:00Z"},{"method":"code"}],
				 "identity":{"id":"5b7c9d1e-2222-4f3a-8b6c-000000000002"},
				 "devices":[{"id":"d1","ip_address":"196.188.1.2","user_agent":"Dart/3.9 (dart:io)","location":"Addis Ababa, ET"}]}""";
		KratosClient.SessionInfo s = KratosClient.sessionInfo(JsonMapper.builder().build().readTree(json));
		assertThat(s.id()).isEqualTo("3c1f6e0a-1111-4a5b-9c2d-000000000001");
		assertThat(s.identityId()).hasToString("5b7c9d1e-2222-4f3a-8b6c-000000000002");
		assertThat(s.active()).isTrue();
		assertThat(s.expiresAt()).isEqualTo("2027-01-20T08:00:00.123Z");
		assertThat(s.methods()).containsExactly("code");
		assertThat(s.devices()).singleElement().satisfies(d -> {
			assertThat(d.ipAddress()).isEqualTo("196.188.1.2");
			assertThat(d.userAgent()).startsWith("Dart/");
		});
	}

	@Test
	void aSessionWithoutIdentityOrDevicesStillReads() throws Exception {
		KratosClient.SessionInfo s = KratosClient.sessionInfo(JsonMapper.builder().build().readTree("{\"id\":\"x\",\"active\":true}"));
		assertThat(s.identityId()).isNull();
		assertThat(s.devices()).isEmpty();
		assertThat(KratosClient.sessionInfo(JsonMapper.builder().build().readTree("{}"))).isNull();
	}

}
