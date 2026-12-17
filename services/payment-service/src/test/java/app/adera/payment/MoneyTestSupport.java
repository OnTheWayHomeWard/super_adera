package app.adera.payment;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import app.adera.payment.clients.AuditClient;
import app.adera.payment.clients.PartnerAccessClient;
import app.adera.payment.ledger.LedgerService;
import app.adera.payment.settings.PaymentSettings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared setup for the integration tests: a real Postgres (Testcontainers), partner-service and the audit log mocked, requests
 * shaped like the gateway forwards them (gateway secret + identity headers).
 */
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
public abstract class MoneyTestSupport {

	public static final String GW = "gw-secret";

	@Autowired protected MockMvc mvc;
	@Autowired protected JsonMapper json;
	@Autowired protected JdbcClient jdbc;
	@Autowired protected LedgerService ledger;
	@Autowired protected TransactionTemplate tx;
	@MockitoBean protected PartnerAccessClient partnerAccess;
	@MockitoBean protected AuditClient audit;

	protected final UUID staffId = UUID.randomUUID();

	/** A partner with one member; {@code roles} are (appId, role) pairs. */
	protected record Member(UUID memberId, UUID partnerId) {
	}

	protected Member member(UUID partnerId, boolean owner, String kyc, Object... appRoles) {
		UUID memberId = UUID.randomUUID();
		List<PartnerAccessClient.AppRole> apps = new ArrayList<>();
		for (int i = 0; i < appRoles.length; i += 2) {
			apps.add(new PartnerAccessClient.AppRole((UUID) appRoles[i], (String) appRoles[i + 1]));
		}
		when(partnerAccess.access(eq(memberId))).thenReturn(Optional.of(new PartnerAccessClient.Access(memberId, partnerId, "ACTIVE", kyc, owner, apps,
				owner ? "Owner Name" : "Member Name", "member-" + memberId.toString().substring(0, 8) + "@example.com",
				new PartnerAccessClient.Company("Shop Share Company", "Shop", "US"))));
		return new Member(memberId, partnerId);
	}

	protected MockHttpServletRequestBuilder asPartner(MockHttpServletRequestBuilder b, Member m) {
		return b.header("X-Gateway-Secret", GW).header("X-Partner-User-Id", m.memberId().toString()).header("X-Partner-Id", m.partnerId().toString())
			.contentType(MediaType.APPLICATION_JSON);
	}

	protected MockHttpServletRequestBuilder asStaff(MockHttpServletRequestBuilder b, String role) {
		return b.header("X-Gateway-Secret", GW).header("X-Staff-Id", staffId.toString()).header("X-Staff-Role", role).contentType(MediaType.APPLICATION_JSON);
	}

	protected JsonNode body(org.springframework.test.web.servlet.ResultActions r) throws Exception {
		return json.readTree(r.andReturn().getResponse().getContentAsString());
	}

	/** A card payment that succeeded at {@code paidAt}, recorded in the ledger like the payment flow does. Returns its id. */
	protected UUID succeededPayment(UUID appId, String currency, long amount, Instant paidAt, Instant availableAt) {
		UUID id = UUID.randomUUID();
		long fee = PaymentSettings.fee(amount, 500);
		tx.executeWithoutResult(s -> {
			jdbc.sql("""
					INSERT INTO payment (id, app_id, environment, user_id, user_alias, order_ref, amount, currency, method, fee_bps, fee, net, status,
					  idempotency_key, request_hash, provider, card_brand, card_last4, expires_at, paid_at, available_at, created_at, updated_at)
					VALUES (:id, :app, 'DEV', :user, 'u_p_test', :ref, :amount, :cur, 'card', 500, :fee, :net, 'SUCCEEDED', :idem, 'h', 'stripe', 'visa', '4242',
					  :paid, :paid, :avail, :paid, :paid)""")
				.param("id", id).param("app", appId).param("user", UUID.randomUUID()).param("ref", "order-" + id.toString().substring(0, 8))
				.param("amount", amount).param("cur", currency).param("fee", fee).param("net", amount - fee).param("idem", id.toString())
				.param("paid", Timestamp.from(paidAt)).param("avail", Timestamp.from(availableAt)).update();
			ledger.paymentSucceeded(id, appId, currency, amount, fee, amount - fee);
		});
		return id;
	}

	protected void auditWorks() {
		org.mockito.Mockito.reset(audit);
	}

	protected void auditDown() {
		org.mockito.Mockito.doThrow(new app.adera.payment.common.ApiException(503, "audit_unavailable")).when(audit)
			.record(any(), any(), any(), any(), any(), any(), any());
	}

}
