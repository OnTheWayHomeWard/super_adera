package app.adera.partner.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

import app.adera.partner.config.PartnerProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Decides who may call what, by path:
 * <ul>
 * <li>{@code /admin/api/**} (staff): through the gateway (shared secret) with the verified {@code X-Staff-Id} and {@code X-Staff-Role};</li>
 * <li>{@code /partner/api/**} (partner portal): through the gateway with the verified {@code X-Partner-User-Id} and {@code X-Partner-Id};</li>
 * <li>{@code /internal/auth/partner} (the gateway's forward-auth): through the gateway;</li>
 * <li>every other {@code /internal/**} (payment-service and others): with the internal secret. The gateway never routes these.</li>
 * </ul>
 * An empty secret disables its check (local dev only; a warning is logged at startup).
 */
@Component
public class TrustFilter extends OncePerRequestFilter {

	public static final String PARTNER_USER = "X-Partner-User-Id";
	public static final String PARTNER = "X-Partner-Id";

	private final byte[] gatewaySecret;
	private final byte[] internalSecret;

	public TrustFilter(PartnerProperties props) {
		this.gatewaySecret = props.gatewaySecret().getBytes(StandardCharsets.UTF_8);
		this.internalSecret = props.internalSecret().getBytes(StandardCharsets.UTF_8);
		if (gatewaySecret.length == 0 || internalSecret.length == 0) {
			logger.warn("GATEWAY_SECRET / INTERNAL_API_SECRET not set: trust checks are disabled (dev only!)");
		}
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
		String path = request.getRequestURI();
		boolean ok = true;
		if (path.startsWith("/admin/api/")) {
			ok = secretOk(request, "X-Gateway-Secret", gatewaySecret) && uuid(request.getHeader("X-Staff-Id"))
					&& StaffRole.parseOrNull(request.getHeader("X-Staff-Role")) != null;
		}
		else if (path.startsWith("/partner/api/")) {
			ok = secretOk(request, "X-Gateway-Secret", gatewaySecret) && uuid(request.getHeader(PARTNER_USER)) && uuid(request.getHeader(PARTNER));
		}
		else if (path.equals("/internal/auth/partner")) {
			ok = secretOk(request, "X-Gateway-Secret", gatewaySecret);
		}
		else if (path.startsWith("/internal/")) {
			ok = secretOk(request, "X-Internal-Secret", internalSecret);
		}
		if (!ok) {
			response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			response.setContentType(MediaType.APPLICATION_JSON_VALUE);
			response.getWriter().write("{\"error\":\"unauthorized\"}");
			return;
		}
		chain.doFilter(request, response);
	}

	private static boolean uuid(String value) {
		try {
			UUID.fromString(String.valueOf(value));
			return true;
		}
		catch (IllegalArgumentException e) {
			return false;
		}
	}

	private static boolean secretOk(HttpServletRequest request, String header, byte[] expected) {
		if (expected.length == 0) {
			return true;
		}
		String sent = request.getHeader(header);
		return sent != null && MessageDigest.isEqual(expected, sent.getBytes(StandardCharsets.UTF_8));
	}

}
