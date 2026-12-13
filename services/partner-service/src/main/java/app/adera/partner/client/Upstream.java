package app.adera.partner.client;

import java.util.Map;
import java.util.function.Supplier;

import app.adera.partner.common.ApiException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls to our other services: their 4xx answers come back as the same {error, fields} (an ApiException), anything else is 503. */
final class Upstream {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private Upstream() {
	}

	static <T> T call(String service, Supplier<T> call) {
		try {
			return call.get();
		}
		catch (HttpClientErrorException e) {
			throw translate(e);
		}
		catch (RestClientException e) {
			throw new ApiException(503, service + "_unavailable");
		}
	}

	@SuppressWarnings("unchecked")
	static ApiException translate(HttpClientErrorException e) {
		String code = "error";
		Map<String, Object> fields = null;
		try {
			JsonNode body = MAPPER.readTree(e.getResponseBodyAsString());
			code = body.path("error").asString("error");
			if (body.has("fields")) {
				fields = MAPPER.convertValue(body.get("fields"), Map.class);
			}
		}
		catch (RuntimeException ignored) {
			// not JSON: keep the generic code
		}
		return new ApiException(e.getStatusCode().value(), code, fields);
	}

}
