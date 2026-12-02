package io.github.muddasirr.ledgerline.reconciliation;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Proves the ledger's two invariants from the raw entries, on a schedule and on demand:
 * every transaction's entries sum to zero, and every account's stored balance equals the
 * sum of its entries. Mismatches are exported as a gauge for alerting.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final JdbcClient jdbc;
    private final AtomicInteger mismatches = new AtomicInteger();

    public ReconciliationService(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        Gauge.builder("ledger.reconciliation.mismatches", mismatches, AtomicInteger::get)
                .description("Accounts or transactions failing ledger invariants at the last run")
                .register(meters);
    }

    public record BalanceMismatch(UUID accountId, long storedBalance, long entrySum) {}

    public record UnbalancedTransaction(UUID transactionId, long sum) {}

    public record Report(int accountsChecked, List<BalanceMismatch> balanceMismatches,
                         List<UnbalancedTransaction> unbalancedTransactions) {
        public boolean healthy() {
            return balanceMismatches.isEmpty() && unbalancedTransactions.isEmpty();
        }
    }

    @Scheduled(cron = "${ledgerline.reconciliation.cron:0 */15 * * * *}")
    public void scheduled() {
        Report report = run();
        if (!report.healthy()) {
            log.error("Ledger reconciliation failed: {}", report);
        }
    }

    // REPEATABLE READ: one snapshot for both queries, so in-flight postings can't cause false alarms.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report run() {
        int accounts = jdbc.sql("SELECT count(*) FROM accounts").query(Integer.class).single();
        List<BalanceMismatch> balances = jdbc.sql("""
                SELECT a.id AS account_id, a.balance AS stored_balance, coalesce(e.total, 0) AS entry_sum
                FROM accounts a
                LEFT JOIN (SELECT account_id, sum(amount) AS total FROM ledger_entries GROUP BY account_id) e
                       ON e.account_id = a.id
                WHERE a.balance <> coalesce(e.total, 0)""")
                .query(BalanceMismatch.class).list();
        List<UnbalancedTransaction> unbalanced = jdbc.sql("""
                SELECT transaction_id, sum(amount) AS sum FROM ledger_entries
                GROUP BY transaction_id HAVING sum(amount) <> 0""")
                .query(UnbalancedTransaction.class).list();
        mismatches.set(balances.size() + unbalanced.size());
        return new Report(accounts, balances, unbalanced);
    }
}
