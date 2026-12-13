package app.adera.notification.partner.auth;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the JWTs Adera hands to partners (launch tokens, activity tickets): RS256 with the one Adera key ({@link SigningKeyHolder}),
 * header {@code {"alg":"RS256","typ":"JWT","kid":<key id>}}, so a partner checks every one of them with the same public key from
 * /.well-known/jwks.json. Callers choose the claims; the issuer is always {@link #ISSUER}.
 */
@Component
public class AderaJwt {

	/** The {@code iss} of every token Adera signs. */
	public static final String ISSUER = "adera";

	private final SigningKeyHolder keys;
	private final JsonMapper mapper;

	public AderaJwt(SigningKeyHolder keys, JsonMapper mapper) {
		this.keys = keys;
		this.mapper = mapper;
	}

	public String keyId() {
		return keys.keyId();
	}

	/** Signs the claims as given (in their order). */
	public String sign(Map<String, Object> claims) {
		Map<String, Object> header = new LinkedHashMap<>();
		header.put("alg", "RS256");
		header.put("typ", "JWT");
		header.put("kid", keys.keyId());
		String signingInput = b64(mapper.writeValueAsBytes(header)) + "." + b64(mapper.writeValueAsBytes(claims));
		// SigningKeyHolder.sign is RSASSA-PKCS1-v1_5 SHA-256 (RS256) in standard base64; a JWT wants URL-safe base64 without padding
		String signature = keys.sign(signingInput).replace('+', '-').replace('/', '_').replace("=", "");
		return signingInput + "." + signature;
	}

	private static String b64(byte[] bytes) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

}
