package app.adera.payment.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

import app.adera.payment.config.PaymentProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Paths that only make sense behind the gateway: it must present the shared secret and the identity it verified.
 * <ul>
 * <li>{@code /admin/api/**} (backoffice staff): X-Staff-Id + X-Staff-Role (gateway forward-auth to registry-service);</li>
 * <li>{@code /api/**} (super app users): X-User-Id (forward-auth to user-service);</li>
 * <li>{@code /partner/api/**} (partner portal): X-Partner-User-Id + X-Partner-Id (forward-auth to partner-service).</li>
 * </ul>
 * An empty secret disables the secret check (local dev only), like in every other service.
 */
@Component
public class GatewayTrustFilter extends OncePerRequestFilter {

	private final byte[] secret;

	public GatewayTrustFilter(PaymentProperties props) {
		this.secret = props.gatewaySecret().getBytes(StandardCharsets.UTF_8);
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String path = request.getRequestURI();
		return !(path.startsWith("/admin/api/") || path.startsWith("/api/") || path.startsWith("/partner/api/"));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
		String path = request.getRequestURI();
		boolean identity;
		if (path.startsWith("/admin/api/")) {
			identity = StaffRole.parseOrNull(request.getHeader("X-Staff-Role")) != null && uuid(request.getHeader("X-Staff-Id"));
		}
		else if (path.startsWith("/partner/api/")) {
			identity = uuid(request.getHeader("X-Partner-User-Id")) && uuid(request.getHeader("X-Partner-Id"));
		}
		else {
			identity = uuid(request.getHeader("X-User-Id"));
		}
		if (!secretOk(request) || !identity) {
			response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			response.setContentType(MediaType.APPLICATION_JSON_VALUE);
			response.getWriter().write("{\"error\":\"unauthorized\"}");
			return;
		}
		chain.doFilter(request, response);
	}

	private boolean secretOk(HttpServletRequest request) {
		return secretMatches(secret, request.getHeader("X-Gateway-Secret"));
	}

	static boolean secretMatches(byte[] expected, String sent) {
		if (expected.length == 0) {
			return true;
		}
		return sent != null && MessageDigest.isEqual(expected, sent.getBytes(StandardCharsets.UTF_8));
	}

	static boolean uuid(String value) {
		try {
			UUID.fromString(String.valueOf(value));
			return true;
		}
		catch (IllegalArgumentException e) {
			return false;
		}
	}

}
