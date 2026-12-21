package app.adera.user.auth;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.user.admin.ApiException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in person's sessions: what biometric sign-in in the super app is built on.
 * <p>
 * The app keeps the Kratos session token in the phone's Keychain / Keystore behind Face ID or a fingerprint. When the
 * user unlocks with biometrics the app calls {@code POST /api/v1/me/sessions/current/extend}, so a person who opens the
 * app keeps their session instead of losing it 30 days after the password or code sign-in. The face or fingerprint never
 * leaves the phone: Adera only ever sees the session token.
 * <ul>
 * <li>{@code GET /api/v1/me/sessions}: where I am signed in ({@code current} marks this device).</li>
 * <li>{@code POST /api/v1/me/sessions/current/extend}: keep this session (a no-op while it is less than a day old: Kratos session.earliest_possible_extend).</li>
 * <li>{@code DELETE /api/v1/me/sessions/{id}}: sign another device out (a lost phone). This device: {@code POST /api/v1/me/logout}.</li>
 * <li>{@code DELETE /api/v1/me/sessions/others}: sign out everywhere except here.</li>
 * </ul>
 * The user id comes from the gateway (forward-auth); the bearer token is needed to know which session is "this one".
 */
@RestController
@RequestMapping("/api/v1/me/sessions")
public class SessionController {

	private final KratosClient kratos;

	public SessionController(KratosClient kratos) {
		this.kratos = kratos;
	}

	@GetMapping
	public Map<String, Object> list(@RequestHeader("X-User-Id") UUID userId,
			@RequestHeader(value = "Authorization", required = false) String authorization) {
		String current = current(userId, authorization).id();
		List<Map<String, Object>> sessions = new ArrayList<>();
		for (KratosClient.SessionInfo s : kratos.activeSessions(userId)) {
			Map<String, Object> view = view(s);
			view.put("current", s.id().equals(current));
			sessions.add(view);
		}
		sessions.sort((a, b) -> Boolean.compare((Boolean) b.get("current"), (Boolean) a.get("current")));
		return Map.of("current", current, "sessions", sessions);
	}

	@PostMapping("/current/extend")
	public Map<String, Object> extend(@RequestHeader("X-User-Id") UUID userId,
			@RequestHeader(value = "Authorization", required = false) String authorization) {
		KratosClient.SessionInfo before = current(userId, authorization);
		KratosClient.SessionInfo after = kratos.extendSession(before.id()).orElse(before);
		Map<String, Object> out = view(after);
		out.put("current", true);
		out.put("extended", after.expiresAt() != null && !after.expiresAt().equals(before.expiresAt()));
		return out;
	}

	@DeleteMapping("/others")
	public Map<String, Object> signOutOthers(@RequestHeader("X-User-Id") UUID userId,
			@RequestHeader(value = "Authorization", required = false) String authorization) {
		String current = current(userId, authorization).id();
		int revoked = 0;
		for (KratosClient.SessionInfo s : kratos.activeSessions(userId)) {
			if (!s.id().equals(current)) {
				kratos.revokeSession(s.id());
				revoked++;
			}
		}
		return Map.of("revoked", revoked);
	}

	@DeleteMapping("/{sessionId}")
	public Map<String, Object> signOut(@RequestHeader("X-User-Id") UUID userId,
			@RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable String sessionId) {
		String current = current(userId, authorization).id();
		if (sessionId.equals(current)) {
			throw new ApiException(409, "use_logout_for_this_device");
		}
		boolean mine = kratos.activeSessions(userId).stream().anyMatch(s -> s.id().equals(sessionId));
		if (!mine) {
			throw new ApiException(404, "not_found");
		}
		kratos.revokeSession(sessionId);
		return Map.of("id", sessionId, "revoked", true);
	}

	/** This device's session; it must belong to the user the gateway vouched for. */
	private KratosClient.SessionInfo current(UUID userId, String authorization) {
		if (LogoutController.bearer(authorization) == null) {
			throw new ApiException(401, "unauthorized");
		}
		KratosClient.SessionInfo s = kratos.currentSession(authorization).orElseThrow(() -> new ApiException(401, "unauthorized"));
		if (s.identityId() != null && !s.identityId().equals(userId)) {
			throw new ApiException(401, "unauthorized");
		}
		return s;
	}

	private static Map<String, Object> view(KratosClient.SessionInfo s) {
		Map<String, Object> v = new LinkedHashMap<>();
		v.put("id", s.id());
		v.put("authenticatedAt", s.authenticatedAt());
		v.put("expiresAt", s.expiresAt());
		v.put("aal", s.aal());
		v.put("methods", s.methods());
		KratosClient.SessionDevice d = s.devices().isEmpty() ? null : s.devices().get(s.devices().size() - 1);
		Map<String, Object> device = null;
		if (d != null) {
			device = new LinkedHashMap<>();
			device.put("ipAddress", d.ipAddress());
			device.put("userAgent", d.userAgent());
			device.put("location", d.location());
		}
		v.put("device", device);
		return v;
	}

}
