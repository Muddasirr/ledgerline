package io.github.muddasirr.ledgerline;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import io.github.muddasirr.ledgerline.partition.PartitionManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class PartitioningTest extends IntegrationTest {

    @Autowired PartitionManager partitions;

    @Test
    void createsMonthlyPartitionsAheadOfTime() {
        YearMonth now = YearMonth.now(ZoneOffset.UTC);
        assertThat(partitions.partitions()).contains(
                "ledger_entries_default",
                PartitionManager.partitionName(now.minusMonths(1)),
                PartitionManager.partitionName(now),
                PartitionManager.partitionName(now.plusMonths(3)));
    }

    @Test
    void rowsStrandedInDefaultAreMovedIntoTheNewPartition() {
        YearMonth future = YearMonth.now(ZoneOffset.UTC).plusMonths(30);
        Instant at = future.atDay(15).atStartOfDay().toInstant(ZoneOffset.UTC);
        UUID tx = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO ledger_entries (transaction_id, account_id, amount, currency, balance_after, created_at)
                VALUES (?, ?, 5, 'USD', 5, ?)""").params(tx, UUID.randomUUID(), Timestamp.from(at)).update();
        assertThat(partitionOf(tx)).isEqualTo("ledger_entries_default");

        assertThat(partitions.ensure(future)).isTrue();

        assertThat(partitionOf(tx)).isEqualTo(PartitionManager.partitionName(future));
        assertThat(partitions.ensure(future)).as("idempotent").isFalse();
        jdbc.sql("DELETE FROM ledger_entries WHERE transaction_id = ?").param(tx).update();
    }

    @Test
    void statementQueriesOnlyScanPartitionsInTheWindow() {
        YearMonth month = YearMonth.now(ZoneOffset.UTC);
        String from = month.atDay(1) + "T00:00:00Z";
        String to = month.plusMonths(1).atDay(1) + "T00:00:00Z";
        List<String> plan = jdbc.sql("""
                EXPLAIN SELECT * FROM ledger_entries
                WHERE account_id = '%s' AND created_at >= '%s' AND created_at < '%s'"""
                        .formatted(UUID.randomUUID(), from, to))
                .query(String.class).list();
        String text = String.join("\n", plan);

        assertThat(text).contains(PartitionManager.partitionName(month));
        assertThat(text).doesNotContain(PartitionManager.partitionName(month.plusMonths(1)))
                .doesNotContain(PartitionManager.partitionName(month.minusMonths(1)))
                .doesNotContain("ledger_entries_default");
    }

    private String partitionOf(UUID tx) {
        return jdbc.sql("SELECT tableoid::regclass::text FROM ledger_entries WHERE transaction_id = ?")
                .param(tx).query(String.class).single();
    }
}
