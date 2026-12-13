package app.adera.partner.member;

import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import app.adera.partner.common.ApiException;
import app.adera.partner.partner.Partner;

/** Who is calling the portal API and what they may do: the owner has every app of the partner as OWNER; a member has their per-app roles. */
public record Access(Member member, Partner partner, Map<UUID, AppRole> apps) {

	public boolean owner() {
		return member.owner();
	}

	/** The caller's role in this app; 404 when the app is not one of theirs (never says whether it exists). */
	public AppRole role(UUID appId) {
		AppRole role = apps.get(appId);
		if (role == null) {
			throw ApiException.notFound();
		}
		return role;
	}

	/** 404 for someone else's app, 403 insufficient_role when the role does not allow it. */
	public AppRole require(UUID appId, String ability) {
		AppRole role = role(appId);
		if (!role.can(ability)) {
			throw ApiException.forbidden("insufficient_role");
		}
		return role;
	}

	/** Company-level things (team, company profile, KYC uploads, payout accounts): the owner only. */
	public void requireOwner() {
		if (!owner()) {
			throw ApiException.forbidden("owner_only");
		}
	}

}
