package app.adera.notification.partner.auth;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import app.adera.notification.partner.PartnerProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Guards {@code /v1/**}: a request is accepted only if
 * <ol>
 * <li>it carries a timestamp within the allowed clock skew,</li>
 * <li>its signature verifies against the partner's registered PUBLIC key (so only the holder of the private key can
 * have produced it), over the method, path, timestamp and a hash of the whole body,</li>
 * <li>the key is active and belongs to the environment this deployment runs (ADERA_ENV; otherwise 403 wrong_environment) and to an app that may run in it,</li>
 * <li>and it comes from one of that app's registered server addresses.</li>
 * </ol>
 * The checks themselves live in {@link PartnerRequestVerifier} (shared with other services through /internal/partner-signatures/verify).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class PartnerAuthFilter extends OncePerRequestFilter {

	static final int MAX_BODY = 64 * 1024;

	private final PartnerRequestVerifier verifier;
	private final byte[] gatewaySecret;

	public PartnerAuthFilter(PartnerRequestVerifier verifier, PartnerProperties props) {
		this.verifier = verifier;
		this.gatewaySecret = props.gatewaySecret().getBytes(StandardCharsets.UTF_8);
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith("/v1/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
		if (body.length > MAX_BODY) {
			reject(response, 413, "request_too_large");
			return;
		}
		String path = request.getRequestURI() + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
		PartnerRequestVerifier.Verdict verdict = verifier.verify(request.getHeader("X-Adera-Key-Id"), request.getHeader("X-Adera-Timestamp"),
				request.getHeader("X-Adera-Signature"), request.getMethod(), path, Signatures.sha256B64(body), clientIp(request));
		if (!verdict.accepted()) {
			reject(response, verdict.status(), verdict.error());
			return;
		}
		request.setAttribute(PartnerContext.ATTR, verdict.context());
		chain.doFilter(new CachedBodyRequest(request, body), response);
	}

	/** The gateway puts the real caller address in X-Client-IP; it is believed only when the gateway secret proves it was the gateway. */
	private String clientIp(HttpServletRequest request) {
		String forwarded = request.getHeader("X-Client-IP");
		boolean fromGateway = gatewaySecret.length == 0 || (request.getHeader("X-Gateway-Secret") != null
				&& MessageDigest.isEqual(gatewaySecret, request.getHeader("X-Gateway-Secret").getBytes(StandardCharsets.UTF_8)));
		return fromGateway && forwarded != null && !forwarded.isBlank() ? forwarded.trim() : request.getRemoteAddr();
	}

	private static void reject(HttpServletResponse response, int status, String code) throws IOException {
		response.setStatus(status);
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.getWriter().write("{\"error\":\"" + code + "\"}");
	}

	/** Lets controllers read the body again after the filter consumed it to verify the signature. */
	static final class CachedBodyRequest extends HttpServletRequestWrapper {

		private final byte[] body;

		CachedBodyRequest(HttpServletRequest request, byte[] body) {
			super(request);
			this.body = body;
		}

		@Override
		public ServletInputStream getInputStream() {
			ByteArrayInputStream in = new ByteArrayInputStream(body);
			return new ServletInputStream() {
				@Override
				public boolean isFinished() {
					return in.available() == 0;
				}

				@Override
				public boolean isReady() {
					return true;
				}

				@Override
				public void setReadListener(ReadListener listener) {
				}

				@Override
				public int read() {
					return in.read();
				}

				@Override
				public int read(byte[] b, int off, int len) {
					return in.read(b, off, len);
				}
			};
		}

		@Override
		public java.io.BufferedReader getReader() {
			return new java.io.BufferedReader(new java.io.InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
		}

		@Override
		public int getContentLength() {
			return body.length;
		}

		@Override
		public long getContentLengthLong() {
			return body.length;
		}

	}

}
