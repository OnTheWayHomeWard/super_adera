package app.adera.partner.member;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import app.adera.partner.common.ApiException;
import app.adera.partner.partner.Partner;
import app.adera.partner.partner.PartnerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccessService {

	private final MemberRepository members;
	private final PartnerRepository partners;

	public AccessService(MemberRepository members, PartnerRepository partners) {
		this.members = members;
		this.partners = partners;
	}

	/**
	 * For a portal request (the gateway already checked the session and set the ids). Re-checked here because a member removed or a
	 * partner suspended a moment ago must lose access at once: 401 with the same codes the gateway uses.
	 */
	@Transactional(readOnly = true)
	public Access of(UUID memberId, UUID partnerId) {
		Member member = members.find(memberId).filter(Member::active).filter(m -> m.partnerId().equals(partnerId))
			.orElseThrow(() -> new ApiException(401, "not_partner"));
		Partner partner = partners.find(partnerId).orElseThrow(() -> new ApiException(401, "not_partner"));
		if (!partner.active()) {
			throw new ApiException(401, "suspended");
		}
		return new Access(member, partner, appsOf(member));
	}

	/** Every app of the partner as OWNER for the owner; the member's own roles otherwise (only apps still linked). */
	public Map<UUID, AppRole> appsOf(Member member) {
		if (member.owner()) {
			Map<UUID, AppRole> all = new LinkedHashMap<>();
			partners.appIds(member.partnerId()).forEach(a -> all.put(a, AppRole.OWNER));
			return all;
		}
		return members.access(member.id());
	}

}
