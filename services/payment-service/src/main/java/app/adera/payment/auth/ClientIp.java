package app.adera.payment.auth;

import jakarta.servlet.http.HttpServletRequest;

/** The caller's address as the gateway saw it (X-Client-IP), else the socket address. For audit entries only. */
public final class ClientIp {

	private ClientIp() {
	}

	public static String of(HttpServletRequest request) {
		String forwarded = request.getHeader("X-Client-IP");
		return forwarded != null && !forwarded.isBlank() ? forwarded.trim() : request.getRemoteAddr();
	}

}
