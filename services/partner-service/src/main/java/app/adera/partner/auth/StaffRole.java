package app.adera.partner.auth;

import app.adera.partner.common.ApiException;

/** The dashboard roles the gateway forwards in X-Staff-Role (same three as registry-service). Higher rank includes everything below. */
public enum StaffRole {

	VIEWER(1), ADMIN(2), SUPER_ADMIN(3);

	private final int rank;

	StaffRole(int rank) {
		this.rank = rank;
	}

	public boolean atLeast(StaffRole needed) {
		return rank >= needed.rank;
	}

	public void require(StaffRole needed) {
		if (!atLeast(needed)) {
			throw ApiException.forbidden("insufficient_role");
		}
	}

	public static StaffRole parseOrNull(String value) {
		try {
			return value == null ? null : valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

}
