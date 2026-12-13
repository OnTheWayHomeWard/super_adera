package app.adera.partner.member;

import java.time.Instant;
import java.util.UUID;

/** A person who signs in to the partner portal for one partner (the owner or a team member). */
public record Member(UUID id, UUID partnerId, UUID identityId, String email, String name, String phone, String title, boolean owner, String status,
		Instant invitedAt, Instant lastSignInAt, Instant createdAt, Instant updatedAt) {

	public boolean active() {
		return "ACTIVE".equals(status);
	}

}
