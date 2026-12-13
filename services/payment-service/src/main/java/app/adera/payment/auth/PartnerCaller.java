package app.adera.payment.auth;

import java.util.List;
import java.util.UUID;

/** A mini app's backend whose ADERA-SIG-1 request was verified ({@link PartnerSignatureFilter}). Handed to controllers as a request attribute. */
public record PartnerCaller(UUID appId, String environment, String keyId, String slug, List<String> capabilities) {

	public static final String ATTR = "adera.partner.caller";

	public boolean can(String capability) {
		return capabilities != null && capabilities.contains(capability);
	}

}
