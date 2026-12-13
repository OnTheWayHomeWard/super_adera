package app.adera.partner.auth;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * A person's role in one mini app. OWNER is the company-level role (the owner has every app of the partner as OWNER); the others are
 * given per app by the owner. What each may do (enforced here and in payment-service; the portal only hides):
 * <pre>
 *                                 OWNER MANAGER DEVELOPER FINANCE VIEWER
 * read config, users, reviews...    y      y        y        y       y
 * create/cancel change requests     y      y        y        -       -
 * read money                        y      y        -        y       y
 * request/cancel withdrawals        y      -        -        y       -
 * payout accounts, team, company    y      -        -        -       -
 * </pre>
 */
public enum AppRole {

	OWNER, MANAGER, DEVELOPER, FINANCE, VIEWER;

	/** Roles the owner may give a member. */
	public static final Set<AppRole> MEMBER_ROLES = EnumSet.of(MANAGER, DEVELOPER, FINANCE, VIEWER);

	public static final String CONFIG_READ = "config.read";
	public static final String REQUESTS_WRITE = "requests.write";
	public static final String MONEY_READ = "money.read";
	public static final String WITHDRAWALS_WRITE = "withdrawals.write";
	public static final String PAYOUTS_MANAGE = "payouts.manage";
	public static final String TEAM_MANAGE = "team.manage";

	public List<String> abilities() {
		return switch (this) {
			case OWNER -> List.of(CONFIG_READ, REQUESTS_WRITE, MONEY_READ, WITHDRAWALS_WRITE, PAYOUTS_MANAGE, TEAM_MANAGE);
			case MANAGER -> List.of(CONFIG_READ, REQUESTS_WRITE, MONEY_READ);
			case DEVELOPER -> List.of(CONFIG_READ, REQUESTS_WRITE);
			case FINANCE -> List.of(CONFIG_READ, MONEY_READ, WITHDRAWALS_WRITE);
			case VIEWER -> List.of(CONFIG_READ, MONEY_READ);
		};
	}

	public boolean can(String ability) {
		return abilities().contains(ability);
	}

	public static AppRole parseMemberRole(Object raw) {
		try {
			AppRole role = valueOf(String.valueOf(raw).trim().toUpperCase(java.util.Locale.ROOT));
			return MEMBER_ROLES.contains(role) ? role : null;
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

}
