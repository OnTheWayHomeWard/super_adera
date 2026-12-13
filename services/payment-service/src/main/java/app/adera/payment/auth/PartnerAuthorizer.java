package app.adera.payment.auth;

import java.util.UUID;

import app.adera.payment.clients.PartnerAccessClient;
import app.adera.payment.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** Turns the forward-auth headers into a {@link PartnerMember} (asking partner-service who they are and what they may do). */
@Component
public class PartnerAuthorizer {

	private final PartnerAccessClient access;

	public PartnerAuthorizer(PartnerAccessClient access) {
		this.access = access;
	}

	public PartnerMember member(HttpServletRequest request) {
		UUID memberId = UUID.fromString(request.getHeader("X-Partner-User-Id"));
		UUID partnerId = UUID.fromString(request.getHeader("X-Partner-Id"));
		PartnerAccessClient.Access a = access.access(memberId).orElseThrow(() -> new ApiException(403, "not_partner"));
		if (!partnerId.equals(a.partnerId())) {
			// the gateway's view and partner-service's disagree (member moved or removed): trust neither
			throw new ApiException(403, "not_partner");
		}
		return new PartnerMember(memberId, partnerId, ClientIp.of(request), a);
	}

}
