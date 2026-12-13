package app.adera.payment.auth;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import app.adera.payment.clients.PartnerAccessClient;
import app.adera.payment.common.ApiException;

/**
 * A signed-in partner portal user with their access (from partner-service). The role table of the contract, enforced here:
 * <pre>
 * read money (balances, transactions, statement, withdrawals) : OWNER MANAGER FINANCE VIEWER   (not DEVELOPER)
 * request/cancel withdrawals                                    : OWNER FINANCE
 * manage payout accounts                                        : the partner's OWNER (company level)
 * </pre>
 */
public record PartnerMember(UUID memberId, UUID partnerId, String ip, PartnerAccessClient.Access access) {

	static final Set<String> MONEY_READ = Set.of("OWNER", "MANAGER", "FINANCE", "VIEWER");
	static final Set<String> WITHDRAW = Set.of("OWNER", "FINANCE");

	public String name() {
		return access.name();
	}

	public boolean owner() {
		return access.owner();
	}

	public String role(UUID appId) {
		return access.appsOrEmpty().stream().filter(a -> appId.equals(a.appId())).map(PartnerAccessClient.AppRole::role).findFirst().orElse(null);
	}

	public boolean canReadMoney(UUID appId) {
		return MONEY_READ.contains(role(appId));
	}

	/** The apps whose money this member may see. */
	public List<UUID> moneyApps() {
		return access.appsOrEmpty().stream().filter(a -> MONEY_READ.contains(a.role())).map(PartnerAccessClient.AppRole::appId).distinct().toList();
	}

	/** May see company-level money things (payout accounts, the bank list): money access to at least one app, or the owner. */
	public void requireAnyMoneyRead() {
		if (!owner() && moneyApps().isEmpty()) {
			throw new ApiException(403, "forbidden");
		}
	}

	/** An app this member cannot see at all answers 404 (as if it did not exist); one they see without money access 403. */
	public void requireMoneyRead(UUID appId) {
		String role = role(appId);
		if (role == null) {
			throw ApiException.notFound();
		}
		if (!MONEY_READ.contains(role)) {
			throw new ApiException(403, "forbidden");
		}
	}

	public void requireWithdraw(UUID appId) {
		requireMoneyRead(appId);
		if (!WITHDRAW.contains(role(appId))) {
			throw new ApiException(403, "forbidden");
		}
		requireActive();
	}

	public void requireOwner() {
		if (!owner()) {
			throw new ApiException(403, "forbidden");
		}
		requireActive();
	}

	public void requireActive() {
		if (!"ACTIVE".equals(access.partnerStatus())) {
			throw new ApiException(403, "suspended");
		}
	}

}
