package app.adera.payment.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import app.adera.payment.MoneyTestSupport;
import app.adera.payment.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** The ledger's invariants against the real database: double entry, append-only, never negative, exactly-once release, row lock. */
@SpringBootTest(properties = { "adera.payment.workers-enabled=false", "adera.payment.gateway-secret=" + MoneyTestSupport.GW })
class LedgerTests extends MoneyTestSupport {

	@Autowired HoldReleaseService releases;

	@Test
	void aSucceededPaymentIsOneBalancedJournalSplittingGrossIntoNetAndFee() {
		UUID app = UUID.randomUUID();
		UUID payment = succeededPayment(app, "USD", 10_000, Instant.now(), Instant.now().plus(Duration.ofDays(7)));
		List<Map<String, Object>> entries = jdbc.sql("""
				SELECT a.kind, e.direction, e.amount FROM ledger_entry e JOIN ledger_account a ON a.id = e.account_id JOIN ledger_journal j ON j.id = e.journal_id
				WHERE j.payment_id = :p ORDER BY e.id""").param("p", payment).query().listOfRows();
		assertThat(entries).extracting(r -> r.get("kind") + " " + r.get("direction") + " " + r.get("amount"))
			.containsExactly("PROVIDER_CLEARING D 10000", "APP_PENDING C 9500", "ADERA_FEES C 500");
		Map<AccountKind, Long> b = ledger.balances(app, "USD");
		assertThat(b.get(AccountKind.APP_PENDING)).isEqualTo(9_500);
		assertThat(b.get(AccountKind.APP_AVAILABLE)).isZero();
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void journalsAndEntriesCannotBeChangedOrDeleted() {
		UUID app = UUID.randomUUID();
		succeededPayment(app, "ETB", 50_000, Instant.now(), Instant.now());
		assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_entry SET amount = amount + 1").update()).hasMessageContaining("append-only");
		assertThatThrownBy(() -> jdbc.sql("DELETE FROM ledger_entry").update()).hasMessageContaining("append-only");
		assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_journal SET memo = 'x'").update()).hasMessageContaining("append-only");
		assertThatThrownBy(() -> jdbc.sql("TRUNCATE ledger_entry CASCADE").update()).hasMessageContaining("append-only");
	}

	@Test
	void anUnbalancedJournalIsRefusedByTheDatabaseAtCommit() {
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			UUID journal = UUID.randomUUID();
			jdbc.sql("INSERT INTO ledger_journal (id, kind, currency, created_at) VALUES (:id, 'TEST', 'USD', now())").param("id", journal).update();
			ledger.lock(UUID.randomUUID(), "USD");
			Long account = jdbc.sql("SELECT id FROM ledger_account WHERE app_id IS NOT NULL ORDER BY id DESC LIMIT 1").query(Long.class).single();
			jdbc.sql("INSERT INTO ledger_entry (journal_id, account_id, direction, amount, balance_after, created_at) VALUES (:j, :a, 'C', 5, 5, now())")
				.param("j", journal).param("a", account).update();
		})).hasStackTraceContaining("does not balance");
		// and in code, before it gets there
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> ledger.post("TEST", UUID.randomUUID(), "USD", null, null, null, null,
				List.of(LedgerService.Line.debit(AccountKind.PROVIDER_CLEARING, 10), LedgerService.Line.credit(AccountKind.APP_PENDING, 9)))))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void anAppBalanceNeverGoesBelowZero() {
		UUID app = UUID.randomUUID();
		succeededPayment(app, "USD", 1_000, Instant.now(), Instant.now());
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			ledger.lock(app, "USD");
			ledger.reserve(UUID.randomUUID(), app, "USD", 1, null); // nothing is available yet (still pending)
		})).isInstanceOf(ApiException.class).hasMessage("insufficient_funds");
		assertThat(ledger.balances(app, "USD").get(AccountKind.APP_AVAILABLE)).isZero();
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void theHoldIsReleasedOnceWhenItIsDueAndNotBefore() {
		UUID app = UUID.randomUUID();
		UUID due = succeededPayment(app, "USD", 2_000, Instant.now().minus(Duration.ofDays(8)), Instant.now().minus(Duration.ofDays(1)));
		UUID notYet = succeededPayment(app, "USD", 4_000, Instant.now(), Instant.now().plus(Duration.ofDays(7)));
		assertThat(releases.releaseDue(List.of(app))).isEqualTo(1);
		assertThat(releases.releaseDue(List.of(app))).isZero();
		Map<AccountKind, Long> b = ledger.balances(app, "USD");
		assertThat(b.get(AccountKind.APP_AVAILABLE)).isEqualTo(1_900);
		assertThat(b.get(AccountKind.APP_PENDING)).isEqualTo(3_800);
		assertThat(jdbc.sql("SELECT released_at IS NOT NULL FROM payment WHERE id = :id").param("id", due).query(Boolean.class).single()).isTrue();
		assertThat(jdbc.sql("SELECT released_at IS NULL FROM payment WHERE id = :id").param("id", notYet).query(Boolean.class).single()).isTrue();
		// a second release journal for the same payment is impossible even by mistake
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> ledger.holdReleased(due, app, "USD", 1_900))).hasMessageContaining("uq_journal_payment_kind");
		assertThat(ledger.check()).isEmpty();
	}

	@Test
	void theRowLockStopsTwoReservationsFromSpendingTheSameMoney() throws Exception {
		UUID app = UUID.randomUUID();
		succeededPayment(app, "USD", 10_000, Instant.now().minus(Duration.ofDays(8)), Instant.now().minus(Duration.ofDays(1)));
		releases.releaseDue(List.of(app));
		long available = ledger.balances(app, "USD").get(AccountKind.APP_AVAILABLE);
		CountDownLatch start = new CountDownLatch(1);
		Callable<String> attempt = () -> {
			start.await();
			try {
				tx.executeWithoutResult(s -> {
					Map<AccountKind, Long> b = ledger.lock(app, "USD");
					if (b.get(AccountKind.APP_AVAILABLE) < available) {
						throw new ApiException(409, "insufficient_funds");
					}
					try {
						Thread.sleep(200); // hold the lock: the other one must wait and then see the new balance
					}
					catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
					ledger.reserve(UUID.randomUUID(), app, "USD", available, null);
				});
				return "ok";
			}
			catch (ApiException e) {
				return e.code();
			}
		};
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<String> a = pool.submit(attempt);
			Future<String> b = pool.submit(attempt);
			start.countDown();
			assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder("ok", "insufficient_funds");
		}
		finally {
			pool.shutdownNow();
		}
		Map<AccountKind, Long> after = ledger.balances(app, "USD");
		assertThat(after.get(AccountKind.APP_AVAILABLE)).isZero();
		assertThat(after.get(AccountKind.APP_RESERVED)).isEqualTo(available);
		assertThat(ledger.check()).isEmpty();
	}

}
