package app.adera.partner.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import app.adera.partner.common.ApiException;
import app.adera.partner.member.AccessService;
import app.adera.partner.member.Member;
import app.adera.partner.member.MemberRepository;
import app.adera.partner.partner.Partner;
import app.adera.partner.partner.PartnerRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** For other services (payment-service checks every portal money request with this). Internal secret; never routed by the gateway. */
@RestController
public class InternalController {

	private final MemberRepository members;
	private final PartnerRepository partners;
	private final AccessService access;

	public InternalController(MemberRepository members, PartnerRepository partners, AccessService access) {
		this.members = members;
		this.partners = partners;
		this.access = access;
	}

	/**
	 * What one portal user may do: {memberId, partnerId, partnerStatus, kycStatus, owner, name, email, company: {legalName, tradeName,
	 * country}, apps: [{appId, role}]}. The owner gets every app of the partner with OWNER. 404 for an unknown or removed member.
	 * Callers may cache it for up to 30 seconds. (payment-service creates the partner's Stripe account from company and email.)
	 */
	@GetMapping("/internal/partner-access/{memberId}")
	@Transactional(readOnly = true)
	public Map<String, Object> partnerAccess(@PathVariable UUID memberId) {
		Member member = members.find(memberId).filter(Member::active).orElseThrow(ApiException::notFound);
		Partner partner = partners.find(member.partnerId()).orElseThrow(ApiException::notFound);
		List<Map<String, Object>> apps = new ArrayList<>();
		for (Map.Entry<UUID, AppRole> e : access.appsOf(member).entrySet()) {
			apps.add(Map.of("appId", e.getKey(), "role", e.getValue().name()));
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("memberId", member.id());
		out.put("partnerId", partner.id());
		out.put("partnerStatus", partner.status());
		out.put("kycStatus", partner.kycStatus());
		out.put("owner", member.owner());
		out.put("name", member.name());
		out.put("email", member.email());
		out.put("company", company(partner));
		out.put("apps", apps);
		return out;
	}

	/**
	 * Which partner runs this app: {appId, partnerId, partnerStatus, kycStatus} (all but appId null when none). payment-service pays
	 * an app's money out automatically only to an ACTIVE, KYC VERIFIED partner.
	 */
	@GetMapping("/internal/app-partner/{appId}")
	@Transactional(readOnly = true)
	public Map<String, Object> appPartner(@PathVariable UUID appId) {
		Partner partner = partners.partnerOfApp(appId).flatMap(partners::find).orElse(null);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("appId", appId);
		out.put("partnerId", partner == null ? null : partner.id());
		out.put("partnerStatus", partner == null ? null : partner.status());
		out.put("kycStatus", partner == null ? null : partner.kycStatus());
		return out;
	}

	private static Map<String, Object> company(Partner partner) {
		Map<String, Object> c = new LinkedHashMap<>();
		c.put("legalName", partner.company() == null ? null : partner.company().legalName());
		c.put("tradeName", partner.company() == null ? null : partner.company().tradeName());
		c.put("country", partner.company() == null ? null : partner.company().country());
		return c;
	}

}
