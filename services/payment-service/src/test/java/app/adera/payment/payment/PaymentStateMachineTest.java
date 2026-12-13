package app.adera.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import app.adera.payment.payment.PaymentStateMachine.Source;
import org.junit.jupiter.api.Test;

class PaymentStateMachineTest {

	static String next(String current, String intent, boolean error, Source source) {
		return PaymentStateMachine.next(current, intent, error, source).status();
	}

	@Test
	void stripeSucceededAlwaysWinsAndSucceededIsFinal() {
		for (String current : new String[] { "CREATED", "REQUIRES_ACTION", "PROCESSING", "FAILED", "EXPIRED" }) {
			assertThat(next(current, "succeeded", false, Source.OBSERVED)).as(current).isEqualTo("SUCCEEDED");
		}
		for (String intent : new String[] { "canceled", "requires_payment_method", "processing", "requires_action" }) {
			assertThat(next("SUCCEEDED", intent, true, Source.CONFIRM)).as(intent).isEqualTo("SUCCEEDED");
		}
	}

	@Test
	void inProgressStates() {
		assertThat(next("CREATED", "processing", false, Source.OBSERVED)).isEqualTo("PROCESSING");
		assertThat(next("CREATED", "requires_action", false, Source.CONFIRM)).isEqualTo("REQUIRES_ACTION");
		assertThat(next("REQUIRES_ACTION", "processing", false, Source.OBSERVED)).isEqualTo("PROCESSING");
		assertThat(next("CREATED", "requires_payment_method", false, Source.CONFIRM)).isEqualTo("CREATED");
		assertThat(next("REQUIRES_ACTION", "requires_payment_method", false, Source.OBSERVED)).isEqualTo("CREATED");
	}

	@Test
	void aDeclineFailsOnlyWhenTheUserIsDoneWithTheSheet() {
		PaymentStateMachine.Decision observed = PaymentStateMachine.next("CREATED", "requires_payment_method", true, Source.OBSERVED);
		assertThat(observed.status()).isEqualTo("CREATED");
		assertThat(observed.recordFailure()).isTrue();
		PaymentStateMachine.Decision confirmed = PaymentStateMachine.next("CREATED", "requires_payment_method", true, Source.CONFIRM);
		assertThat(confirmed.status()).isEqualTo("FAILED");
		assertThat(confirmed.recordFailure()).isTrue();
		assertThat(next("REQUIRES_ACTION", "requires_payment_method", true, Source.CONFIRM)).isEqualTo("FAILED");
		assertThat(next("CREATED", "canceled", false, Source.OBSERVED)).isEqualTo("FAILED");
	}

	@Test
	void failedAndExpiredStayUnlessMoneyWasTaken() {
		assertThat(next("FAILED", "requires_action", false, Source.OBSERVED)).isEqualTo("FAILED");
		assertThat(next("EXPIRED", "processing", false, Source.OBSERVED)).isEqualTo("EXPIRED");
		assertThat(next("EXPIRED", "canceled", false, Source.OBSERVED)).isEqualTo("EXPIRED");
	}

}
