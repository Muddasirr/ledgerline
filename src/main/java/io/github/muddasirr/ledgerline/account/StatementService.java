package io.github.muddasirr.ledgerline.account;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import io.github.muddasirr.ledgerline.web.LedgerException;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Account statements with keyset pagination. The time window in the WHERE clause is what lets
 * Postgres prune to just the monthly partitions it covers; the (created_at, id) cursor keeps
 * deep pages as cheap as the first one, unlike OFFSET.
 */
@Service
public class StatementService {

    private final JdbcClient jdbc;

    public StatementService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Line(long entryId, UUID transactionId, long amount, long balanceAfter, Instant createdAt) {}

    public record Page(List<Line> lines, String nextCursor) {}

    public Page statement(UUID accountId, Instant from, Instant to, int limit, String cursor) {
        if (!from.isBefore(to)) {
            throw LedgerException.badRequest("INVALID_RANGE", "'from' must be before 'to'");
        }
        Instant afterTs = from.minusNanos(1000);
        long afterId = Long.MIN_VALUE;
        if (cursor != null && !cursor.isBlank()) {
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                int sep = decoded.lastIndexOf('|');
                afterTs = Instant.parse(decoded.substring(0, sep));
                afterId = Long.parseLong(decoded.substring(sep + 1));
            } catch (RuntimeException e) {
                throw LedgerException.badRequest("INVALID_CURSOR", "Malformed cursor");
            }
        }
        List<Line> lines = jdbc.sql("""
                SELECT id AS entry_id, transaction_id, amount, balance_after, created_at
                FROM ledger_entries
                WHERE account_id = ? AND created_at >= ? AND created_at < ?
                  AND (created_at, id) > (?, ?)
                ORDER BY created_at, id
                LIMIT ?""")
                .params(accountId, Timestamp.from(from), Timestamp.from(to), Timestamp.from(afterTs), afterId, limit + 1)
                .query(Line.class).list();
        String next = null;
        if (lines.size() > limit) {
            lines = lines.subList(0, limit);
            Line last = lines.get(limit - 1);
            next = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((last.createdAt() + "|" + last.entryId()).getBytes(StandardCharsets.UTF_8));
        }
        return new Page(lines, next);
    }
}
