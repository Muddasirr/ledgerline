package io.github.muddasirr.ledgerline.partition;

import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import io.github.muddasirr.ledgerline.LedgerProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps monthly partitions of {@code ledger_entries} created ahead of time.
 *
 * <p>Runs on startup and nightly. A transaction-scoped advisory lock makes it safe when every
 * replica runs it at once. If rows already landed in the DEFAULT partition for a month (for
 * example the job was down over a month boundary), they are moved into the new partition in the
 * same transaction before it is attached. Postgres would otherwise refuse the ATTACH.
 */
@Component
public class PartitionManager {

    private static final Logger log = LoggerFactory.getLogger(PartitionManager.class);
    private static final DateTimeFormatter SUFFIX = DateTimeFormatter.ofPattern("yyyy_MM");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int monthsAhead;

    public PartitionManager(JdbcTemplate jdbc, TransactionTemplate tx, Clock clock, LedgerProperties props) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.monthsAhead = props.partitions().monthsAhead();
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "${ledgerline.partitions.cron:0 15 2 * * *}", zone = "UTC")
    public void maintain() {
        YearMonth current = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        List<String> created = new ArrayList<>();
        for (int i = -1; i <= monthsAhead; i++) {
            YearMonth month = current.plusMonths(i);
            if (ensure(month)) {
                created.add(partitionName(month));
            }
        }
        if (!created.isEmpty()) {
            log.info("Created ledger partitions {}", created);
        }
    }

    /** Create (and attach) the partition for {@code month}. Returns false if it already existed. */
    public boolean ensure(YearMonth month) {
        String name = partitionName(month);
        Boolean created = tx.execute(status -> {
            jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext('ledger_entries_partitions'))", Object.class);
            if (exists(name)) {
                return false;
            }
            String from = month.atDay(1).toString() + " 00:00:00+00";
            String to = month.plusMonths(1).atDay(1).toString() + " 00:00:00+00";
            // Block inserts that would hit DEFAULT while rows are moved out of it.
            jdbc.execute("LOCK TABLE ledger_entries_default IN ACCESS EXCLUSIVE MODE");
            jdbc.execute("CREATE TABLE " + name + " (LIKE ledger_entries INCLUDING DEFAULTS INCLUDING CONSTRAINTS)");
            int moved = jdbc.update("""
                    WITH moved AS (
                        DELETE FROM ledger_entries_default
                        WHERE created_at >= ?::timestamptz AND created_at < ?::timestamptz
                        RETURNING *)
                    INSERT INTO %s SELECT * FROM moved""".formatted(name), from, to);
            jdbc.execute("ALTER TABLE ledger_entries ATTACH PARTITION " + name
                    + " FOR VALUES FROM ('" + from + "') TO ('" + to + "')");
            if (moved > 0) {
                log.warn("Moved {} rows from ledger_entries_default into {}", moved, name);
            }
            return true;
        });
        return Boolean.TRUE.equals(created);
    }

    public List<String> partitions() {
        return jdbc.queryForList("""
                SELECT c.relname FROM pg_inherits i
                JOIN pg_class c ON c.oid = i.inhrelid
                JOIN pg_class p ON p.oid = i.inhparent
                WHERE p.relname = 'ledger_entries' ORDER BY c.relname""", String.class);
    }

    public static String partitionName(YearMonth month) {
        return "ledger_entries_" + month.format(SUFFIX);
    }

    private boolean exists(String name) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, name));
    }
}
