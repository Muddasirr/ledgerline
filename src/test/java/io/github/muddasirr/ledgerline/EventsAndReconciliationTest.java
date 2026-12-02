package io.github.muddasirr.ledgerline;

import java.time.Duration;
import java.util.UUID;

import io.github.muddasirr.ledgerline.reconciliation.ReconciliationService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EventsAndReconciliationTest extends IntegrationTest {

    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired ReconciliationService reconciliation;

    @Test
    void postingsFlowThroughOutboxAndKafkaIntoTheReadModel() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        UUID b = openAccount(customer(), "USD");
        deposit(a, 1_000, "USD");
        transfer(alice, "e-1", a, b, 250, "USD").andExpect(status().isCreated());
        transfer(alice, "e-2", a, b, 50, "USD").andExpect(status().isCreated());

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            var volumes = getJson(alice, "/api/v1/accounts/" + a + "/daily-volumes");
            assertThat(volumes).hasSize(1);
            assertThat(volumes.get(0).get("debits").asLong()).isEqualTo(300);
            assertThat(volumes.get(0).get("credits").asLong()).isEqualTo(1_000);
            assertThat(volumes.get(0).get("txCount").asInt()).isEqualTo(3);
        });
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM ledger_transactions WHERE from_account_id = ? OR to_account_id = ?) "
                + "AND published_at IS NULL").params(a, a).query(Long.class).single()).isZero();
    }

    @Test
    void redeliveredEventsAreCountedOnce() throws Exception {
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        String event = """
                {"eventId":"%s","eventType":"LedgerTransactionPosted","transactionId":"%s",
                 "fromAccountId":"%s","toAccountId":"%s","amount":40,"currency":"USD",
                 "kind":"TRANSFER","occurredAt":"2026-01-10T10:00:00Z"}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), from, to);
        kafka.send("ledger.transactions", from.toString(), event).get();
        kafka.send("ledger.transactions", from.toString(), event).get();

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(jdbc.sql("SELECT credits FROM daily_volumes WHERE account_id = ?")
                        .param(to).query(Long.class).optional()).contains(40L));
        Thread.sleep(1_000);
        assertThat(jdbc.sql("SELECT tx_count FROM daily_volumes WHERE account_id = ?")
                .param(to).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void reconciliationDetectsATamperedBalance() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        deposit(a, 500, "USD");
        assertThat(reconciliation.run().balanceMismatches()).noneMatch(m -> m.accountId().equals(a));

        jdbc.sql("UPDATE accounts SET balance = balance + 1 WHERE id = ?").param(a).update();
        try {
            var report = reconciliation.run();
            assertThat(report.healthy()).isFalse();
            assertThat(report.balanceMismatches()).anySatisfy(m -> {
                assertThat(m.accountId()).isEqualTo(a);
                assertThat(m.storedBalance()).isEqualTo(501);
                assertThat(m.entrySum()).isEqualTo(500);
            });
        } finally {
            jdbc.sql("UPDATE accounts SET balance = balance - 1 WHERE id = ?").param(a).update();
        }
    }
}
