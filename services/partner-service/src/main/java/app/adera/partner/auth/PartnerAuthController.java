package app.adera.partner.auth;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;

import app.adera.partner.config.PartnerProperties;
import app.adera.partner.member.Member;
import app.adera.partner.member.MemberRepository;
import app.adera.partner.partner.Partner;
import app.adera.partner.partner.PartnerRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The gateway's forward-auth for every {@code /partner/api/v1/*} request. 200 with {@code X-Partner-User-Id} (the member id) and
 * {@code X-Partner-Id} (the company id), which the gateway sets on the forwarded request (replacing anything the client sent). Otherwise
 * 401 with {"error": not_signed_in | aal2_required | not_partner | suspended}:
 * <ul>
 * <li>not_signed_in: no session, or it expired or was revoked;</li>
 * <li>aal2_required: signed in with the emailed code but the authenticator-app step is missing (or not set up yet);</li>
 * <li>not_partner: the session is not a partner identity, or the person is no longer a member;</li>
 * <li>suspended: the partner company is suspended.</li>
 * </ul>
 */
@RestController
public class PartnerAuthController {

	private final KratosClient kratos;
	private final MemberRepository members;
	private final PartnerRepository partners;
	private final PartnerProperties props;
	private final Clock clock;

	public PartnerAuthController(KratosClient kratos, MemberRepository members, PartnerRepository partners, PartnerProperties props, Clock clock) {
		this.kratos = kratos;
		this.members = members;
		this.partners = partners;
		this.props = props;
		this.clock = clock;
	}

	@GetMapping("/internal/auth/partner")
	public ResponseEntity<Map<String, String>> verify(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestHeader(value = "Cookie", required = false) String cookie) {
		KratosClient.WhoamiResult result = kratos.whoami(authorization, cookie);
		if (result.outcome() == KratosClient.Outcome.INVALID) {
			return refuse("not_signed_in");
		}
		if (result.outcome() == KratosClient.Outcome.MFA_REQUIRED) {
			return refuse("aal2_required");
		}
		KratosClient.Session session = result.session();
		if (!KratosClient.SCHEMA.equals(session.schemaId())) {
			return refuse("not_partner");
		}
		Optional<Member> member = members.findByIdentity(session.identityId()).filter(Member::active);
		if (member.isEmpty()) {
			return refuse("not_partner");
		}
		Optional<Partner> partner = partners.find(member.get().partnerId());
		if (partner.isEmpty()) {
			return refuse("not_partner");
		}
		if (!partner.get().active()) {
			return refuse("suspended");
		}
		if (props.requireAal2() && !session.isAal2()) {
			return refuse("aal2_required");
		}
		members.signedIn(member.get().id(), clock.instant());
		return ResponseEntity.ok()
			.header(TrustFilter.PARTNER_USER, member.get().id().toString())
			.header(TrustFilter.PARTNER, partner.get().id().toString())
			.body(Map.of("status", "ok"));
	}

	private static ResponseEntity<Map<String, String>> refuse(String code) {
		return ResponseEntity.status(401).body(Map.of("error", code));
	}

}
