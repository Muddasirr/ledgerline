package io.github.muddasirr.ledgerline;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.github.muddasirr.ledgerline.idempotency.IdempotentPoster;
import io.github.muddasirr.ledgerline.ledger.Caller;
import io.github.muddasirr.ledgerline.ledger.Kind;
import io.github.muddasirr.ledgerline.ledger.PostingCommand;
import io.github.muddasirr.ledgerline.reconciliation.ReconciliationService;
import io.github.muddasirr.ledgerline.web.LedgerException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** Hammers the posting path from many threads at once: no overdraft, no lost update, no deadlock. */
class ConcurrencyTest extends IntegrationTest {

    @Autowired IdempotentPoster poster;
    @Autowired ReconciliationService reconciliation;

    @Test
    void concurrentSpendingNeverOverdraws() throws Exception {
        String owner = "user-" + UUID.randomUUID();
        UUID a = openAccount(token(owner, "ledger:read", "ledger:write"), "USD");
        UUID b = openAccount(customer(), "USD");
        deposit(a, 300, "USD");

        // 40 transfers of 10 against a balance of 300: exactly 30 can succeed.
        List<String> outcomes = runConcurrently(40, i -> () -> {
            try {
                poster.post(new PostingCommand(Kind.TRANSFER, a, b, 10, "USD", null),
                        new Caller(owner, false), "spend-" + i);
                return "ok";
            } catch (LedgerException e) {
                return e.code();
            }
        });

        assertThat(outcomes).filteredOn("ok"::equals).hasSize(30);
        assertThat(outcomes).filteredOn("INSUFFICIENT_FUNDS"::equals).hasSize(10);
        assertThat(balance(a)).isZero();
        assertThat(balance(b)).isEqualTo(300);
        assertThat(reconciliation.run().healthy()).isTrue();
    }

    @Test
    void opposingTransfersDoNotDeadlock() throws Exception {
        String u1 = "user-" + UUID.randomUUID();
        String u2 = "user-" + UUID.randomUUID();
        UUID a = openAccount(token(u1, "ledger:read", "ledger:write"), "USD");
        UUID b = openAccount(token(u2, "ledger:read", "ledger:write"), "USD");
        deposit(a, 1_000, "USD");
        deposit(b, 1_000, "USD");

        List<String> outcomes = runConcurrently(60, i -> () -> {
            boolean forward = i % 2 == 0;
            poster.post(new PostingCommand(Kind.TRANSFER, forward ? a : b, forward ? b : a, 7, "USD", null),
                    new Caller(forward ? u1 : u2, false), "x-" + i);
            return "ok";
        });

        assertThat(outcomes).containsOnly("ok").hasSize(60);
        assertThat(balance(a) + balance(b)).isEqualTo(2_000);
        assertThat(balance(a)).isEqualTo(1_000);
    }

    @Test
    void duplicateRequestsRacingWithOneKeyPostOnce() throws Exception {
        String owner = "user-" + UUID.randomUUID();
        UUID a = openAccount(token(owner, "ledger:read", "ledger:write"), "USD");
        UUID b = openAccount(customer(), "USD");
        deposit(a, 1_000, "USD");

        List<String> outcomes = runConcurrently(20, i -> () -> {
            try {
                var posting = poster.post(new PostingCommand(Kind.TRANSFER, a, b, 100, "USD", "dup"),
                        new Caller(owner, false), "same-key");
                return posting.replayed() ? "replayed" : "posted";
            } catch (LedgerException e) {
                return e.code();
            }
        });

        assertThat(outcomes).filteredOn("posted"::equals).hasSize(1);
        assertThat(outcomes).allMatch(o -> o.equals("posted") || o.equals("replayed")
                || o.equals("IDEMPOTENCY_IN_PROGRESS"));
        assertThat(balance(a)).isEqualTo(900);
    }

    interface Task { Callable<String> make(int i); }

    private static List<String> runConcurrently(int n, Task task) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(task.make(i)));
            }
            List<String> results = new ArrayList<>();
            for (var f : futures) {
                results.add(f.get());
            }
            return results;
        }
    }
}
