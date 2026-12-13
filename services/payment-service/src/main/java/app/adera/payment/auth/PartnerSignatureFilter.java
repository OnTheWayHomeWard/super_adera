package app.adera.payment.auth;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import app.adera.payment.clients.NotificationClient;
import app.adera.payment.common.UpstreamUnavailableException;
import app.adera.payment.config.PaymentProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Guards {@code /v1/**} (the mini app backend API) with ADERA-SIG-1, exactly like {@code POST /v1/notifications}: the checks run
 * in notification-service ({@code /internal/partner-signatures/verify}, the one implementation of the scheme: timestamp skew,
 * the partner's public key, key state and environment, app usable here, allowed server address). We send the method, the path
 * with query, a SHA-256 of the exact body bytes and the caller's address; the body itself never leaves this service.
 *
 * <p>Every {@code /v1} answer (errors included) is signed with Adera's key over status, body hash and the request signature
 * ({@code /internal/partner-signatures/sign-response}), so partners verify our answers with the same JWKS key as notification answers.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class PartnerSignatureFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(PartnerSignatureFilter.class);
	static final int MAX_BODY = 64 * 1024;

	private final NotificationClient notification;
	private final byte[] gatewaySecret;

	public PartnerSignatureFilter(NotificationClient notification, PaymentProperties props) {
		this.notification = notification;
		this.gatewaySecret = props.gatewaySecret().getBytes(StandardCharsets.UTF_8);
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith("/v1/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
		ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
		try {
			HttpServletRequest verified = verify(request, wrapper);
			if (verified != null) {
				chain.doFilter(verified, wrapper);
			}
		}
		finally {
			sign(request, wrapper);
			wrapper.copyBodyToResponse();
		}
	}

	/** @return the request to continue with (its body readable again), or null when it was refused (the answer is written) */
	private HttpServletRequest verify(HttpServletRequest request, HttpServletResponse response) throws IOException {
		byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
		if (body.length > MAX_BODY) {
			reject(response, 413, "request_too_large");
			return null;
		}
		String path = request.getRequestURI() + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
		String keyId = request.getHeader("X-Adera-Key-Id");
		String timestamp = request.getHeader("X-Adera-Timestamp");
		String signature = request.getHeader("X-Adera-Signature");
		if (blank(keyId) || blank(timestamp) || blank(signature)) {
			reject(response, 401, "missing_signature");
			return null;
		}
		NotificationClient.Verdict verdict;
		try {
			verdict = notification.verify(keyId.trim(), timestamp.trim(), signature.trim(), request.getMethod(), path, sha256(body), clientIp(request));
		}
		catch (UpstreamUnavailableException e) {
			log.error("partner auth: {}", e.getMessage());
			reject(response, 503, "service_unavailable");
			return null;
		}
		if (verdict == null || !verdict.accepted()) {
			int status = verdict == null || verdict.status() == null ? 503 : verdict.status();
			reject(response, status, verdict == null || verdict.error() == null ? "service_unavailable" : verdict.error());
			return null;
		}
		request.setAttribute(PartnerCaller.ATTR, new PartnerCaller(verdict.appId(), verdict.environment(), verdict.keyId(), verdict.slug(),
				verdict.capabilities() == null ? java.util.List.of() : verdict.capabilities()));
		return new CachedBodyRequest(request, body);
	}

	private void sign(HttpServletRequest request, ContentCachingResponseWrapper wrapper) {
		String requestSignature = request.getHeader("X-Adera-Signature");
		try {
			NotificationClient.ResponseSignature s = notification.signResponse(wrapper.getStatus(), sha256(wrapper.getContentAsByteArray()),
					requestSignature == null ? "" : requestSignature.trim());
			wrapper.setHeader("X-Adera-Key-Id", s.keyId());
			wrapper.setHeader("X-Adera-Timestamp", s.timestamp());
			wrapper.setHeader("X-Adera-Signature", s.signature());
		}
		catch (RuntimeException e) {
			// the answer goes out unsigned: partners must treat it as unverified (a create can be retried with the same idempotencyKey)
			log.error("could not sign a /v1 response: {}", e.getMessage());
		}
	}

	/** The gateway puts the real caller address in X-Client-IP; it is believed only when the gateway secret proves it was the gateway. */
	private String clientIp(HttpServletRequest request) {
		String forwarded = request.getHeader("X-Client-IP");
		boolean fromGateway = gatewaySecret.length == 0 || (request.getHeader("X-Gateway-Secret") != null
				&& MessageDigest.isEqual(gatewaySecret, request.getHeader("X-Gateway-Secret").getBytes(StandardCharsets.UTF_8)));
		return fromGateway && forwarded != null && !forwarded.isBlank() ? forwarded.trim() : request.getRemoteAddr();
	}

	static String sha256(byte[] data) {
		try {
			return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(data));
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}

	private static void reject(HttpServletResponse response, int status, String code) throws IOException {
		response.setStatus(status);
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.getWriter().write("{\"error\":\"" + code + "\"}");
	}

	/** Lets controllers read the body again after the filter consumed it to hash it. */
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
