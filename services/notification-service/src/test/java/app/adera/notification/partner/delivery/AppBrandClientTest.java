package app.adera.notification.partner.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import app.adera.notification.partner.PartnerProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class AppBrandClientTest {

	private static AppBrandClient client(String publicApiUrl) {
		PartnerProperties props = new PartnerProperties("dev", false, "", "", "http://127.0.0.1:9", "http://127.0.0.1:9", "", "", 5, false, "fake", "", "");
		return new AppBrandClient(props, RestClient.builder(), publicApiUrl);
	}

	@Test
	void theLogoLinkIsHttpsUnderTheGatewayAndNeverPlainHttp() {
		UUID app = UUID.randomUUID();
		UUID image = UUID.randomUUID();
		assertThat(client("https://api.example.test/").logoUrl(app, image)).isEqualTo("https://api.example.test/api/v1/app-logos/" + app + "/" + image + ".png");
		assertThat(client("http://157.245.133.250:9080").logoUrl(app, image)).isNull();
		assertThat(client("").logoUrl(app, image)).isNull();
		assertThat(client("https://api.example.test").logoUrl(app, null)).isNull();
	}

	@Test
	void anUnreachableRegistryMeansNoBrandNotAFailedPush() {
		assertThat(client("https://api.example.test").brand(UUID.randomUUID())).isEmpty();
		assertThat(client("https://api.example.test").brand(null)).isEmpty();
	}

}
