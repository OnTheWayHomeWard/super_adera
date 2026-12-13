package app.adera.payment.auth;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

/** Who is making a staff change (from the headers the gateway sets after checking the staff session). */
public record StaffActor(UUID id, StaffRole role, String ip) {

	public static StaffActor of(UUID id, StaffRole role, HttpServletRequest request) {
		return new StaffActor(id, role, ClientIp.of(request));
	}

}
