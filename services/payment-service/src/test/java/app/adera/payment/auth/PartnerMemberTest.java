package app.adera.payment.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import app.adera.payment.clients.PartnerAccessClient;
import app.adera.payment.common.ApiException;
import org.junit.jupiter.api.Test;

/** The contract's role table for money, enforced server-side. */
class PartnerMemberTest {

	final UUID app = UUID.randomUUID();
	final UUID other = UUID.randomUUID();

	PartnerMember as(String role, boolean owner, String partnerStatus) {
		UUID id = UUID.randomUUID();
		return new PartnerMember(id, UUID.randomUUID(), "203.0.113.1",
				new PartnerAccessClient.Access(id, UUID.randomUUID(), partnerStatus, "VERIFIED", owner, List.of(new PartnerAccessClient.AppRole(app, role)), null));
	}

	@Test
	void whoMayReadMoney() {
		for (String role : List.of("OWNER", "MANAGER", "FINANCE", "VIEWER")) {
			assertThatCode(() -> as(role, false, "ACTIVE").requireMoneyRead(app)).as(role).doesNotThrowAnyException();
		}
		assertThatThrownBy(() -> as("DEVELOPER", false, "ACTIVE").requireMoneyRead(app)).isInstanceOf(ApiException.class).hasMessage("forbidden");
		assertThat(as("DEVELOPER", false, "ACTIVE").moneyApps()).isEmpty();
		// an app the member has nothing to do with looks like it does not exist
		assertThatThrownBy(() -> as("OWNER", true, "ACTIVE").requireMoneyRead(other)).hasMessage("not_found");
	}

	@Test
	void whoMayWithdraw() {
		assertThatCode(() -> as("OWNER", true, "ACTIVE").requireWithdraw(app)).doesNotThrowAnyException();
		assertThatCode(() -> as("FINANCE", false, "ACTIVE").requireWithdraw(app)).doesNotThrowAnyException();
		for (String role : List.of("MANAGER", "VIEWER", "DEVELOPER")) {
			assertThatThrownBy(() -> as(role, false, "ACTIVE").requireWithdraw(app)).as(role).isInstanceOf(ApiException.class).hasMessage("forbidden");
		}
		assertThatThrownBy(() -> as("FINANCE", false, "SUSPENDED").requireWithdraw(app)).hasMessage("suspended");
	}

	@Test
	void onlyTheOwnerManagesPayoutAccounts() {
		assertThatCode(() -> as("OWNER", true, "ACTIVE").requireOwner()).doesNotThrowAnyException();
		for (String role : List.of("MANAGER", "FINANCE", "VIEWER", "DEVELOPER")) {
			assertThatThrownBy(() -> as(role, false, "ACTIVE").requireOwner()).as(role).hasMessage("forbidden");
		}
	}

}
