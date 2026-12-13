package app.adera.partner.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
public class AppConfig {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

	/** Prototype on purpose: each client customises its own copy (base URL), so they never share one. Short timeouts: a slow
	 * neighbour must not hold portal requests (and the gateway's forward-auth) for long. */
	@Bean
	@Scope("prototype")
	RestClient.Builder restClientBuilder() {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(3000);
		factory.setReadTimeout(10000);
		return RestClient.builder().requestFactory(factory);
	}

}
