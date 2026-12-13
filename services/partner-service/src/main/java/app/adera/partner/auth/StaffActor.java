package app.adera.partner.auth;

import java.util.UUID;

/** The staff member making an admin change (from the gateway-verified headers) and where they call from. */
public record StaffActor(UUID id, StaffRole role, String ip) {
}
