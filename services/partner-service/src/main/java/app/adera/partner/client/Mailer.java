package app.adera.partner.client;

import java.util.LinkedHashMap;
import java.util.Map;

import app.adera.partner.config.PartnerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The invitation email. It goes the same way as every email Adera sends (the codes Kratos sends included): notification-service's
 * courier endpoint, which picks the provider (dev: Mailpit, live: Resend) and applies the per-recipient limits. The invitation carries
 * no secret: the person signs in with their address (emailed one-time code) and then sets up an authenticator app.
 */
@Component
public class Mailer {

	private static final Logger log = LoggerFactory.getLogger(Mailer.class);

	private final RestClient notification;
	private final String portalUrl;

	public Mailer(PartnerProperties props, RestClient.Builder builder) {
		this.notification = builder.clone().baseUrl(props.notificationUrl()).build();
		this.portalUrl = props.portalUrl();
	}

	/** Best effort: false when it could not be handed over (the owner or staff can resend it). */
	public boolean invite(String email, String name, String company, boolean owner) {
		String role = owner ? "as its owner" : "to its team";
		String subject = "You are invited to the Adera partner portal";
		String text = "Hello " + name + ",\n\n" + company + " added you " + role + " on the Adera partner portal.\n\n"
				+ "Sign in at " + portalUrl + " with this email address. We email you a one-time code; then you set up an authenticator app "
				+ "(Google Authenticator, Microsoft Authenticator or similar). There is no password.\n\n"
				+ "If you did not expect this, you can ignore this email.\n\nAdera";
		String html = "<p>Hello " + escape(name) + ",</p><p>" + escape(company) + " added you " + role + " on the Adera partner portal.</p>"
				+ "<p>Sign in at <a href=\"" + escape(portalUrl) + "\">" + escape(portalUrl) + "</a> with this email address. We email you a one-time code; "
				+ "then you set up an authenticator app (Google Authenticator, Microsoft Authenticator or similar). There is no password.</p>"
				+ "<p>If you did not expect this, you can ignore this email.</p><p>Adera</p>";
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("recipient", email);
		body.put("subject", subject);
		body.put("body", text);
		body.put("htmlBody", html);
		body.put("templateType", "partner_invite");
		try {
			notification.post().uri("/internal/kratos/email").contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
			return true;
		}
		catch (RuntimeException e) {
			log.warn("invitation email not handed over: {}", e.getMessage());
			return false;
		}
	}

	private static String escape(String s) {
		return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

}
