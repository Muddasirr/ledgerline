package io.github.muddasirr.ledgerline.ledger;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.muddasirr.ledgerline.account.Account;
import io.github.muddasirr.ledgerline.account.AccountRepository;
import io.github.muddasirr.ledgerline.account.Postings;
import io.github.muddasirr.ledgerline.outbox.OutboxWriter;
import io.github.muddasirr.ledgerline.web.LedgerException;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Double-entry posting. Everything for one posting happens in a single database
 * transaction: lock both accounts, check the rules, update balances, append two
 * entries that sum to zero, and write the outbox event that Kafka consumers see.
 */
@Service
public class LedgerService {

    public static final String EVENT_POSTED = "LedgerTransactionPosted";

    private final AccountRepository accounts;
    private final LedgerTransactionRepository transactions;
    private final JdbcClient jdbc;
    private final OutboxWriter outbox;
    private final Clock clock;
    private final MeterRegistry meters;

    public LedgerService(AccountRepository accounts, LedgerTransactionRepository transactions, JdbcClient jdbc,
                         OutboxWriter outbox, Clock clock, MeterRegistry meters) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
        this.meters = meters;
    }

    @Transactional
    public Posting post(PostingCommand cmd, Caller caller, String idempotencyKey) {
        String fingerprint = cmd.fingerprint();
        var previous = transactions.findByClientIdAndIdempotencyKey(caller.id(), idempotencyKey);
        if (previous.isPresent()) {
            return replay(previous.get(), fingerprint);
        }
        try {
            Posting posting = apply(cmd, caller, idempotencyKey, fingerprint);
            count(cmd.kind(), "posted");
            return posting;
        } catch (LedgerException e) {
            count(cmd.kind(), e.code().toLowerCase());
            throw e;
        }
    }

    /** Used when two requests with the same key raced past the Redis lock and the unique constraint caught it. */
    @Transactional(readOnly = true)
    public Posting replay(Caller caller, String idempotencyKey, String fingerprint) {
        return transactions.findByClientIdAndIdempotencyKey(caller.id(), idempotencyKey)
                .map(tx -> replay(tx, fingerprint))
                .orElseThrow(() -> LedgerException.conflict("IDEMPOTENCY_IN_PROGRESS", "Retry the request"));
    }

    private Posting replay(LedgerTransaction tx, String fingerprint) {
        if (!tx.getRequestHash().equals(fingerprint)) {
            throw LedgerException.unprocessable("IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used with a different request body");
        }
        count(tx.getKind(), "replayed");
        return new Posting(tx, true);
    }

    private Posting apply(PostingCommand cmd, Caller caller, String idempotencyKey, String fingerprint) {
        UUID fromId = cmd.kind() == Kind.DEPOSIT ? systemAccountFor(cmd.currency()) : cmd.from();
        if (fromId.equals(cmd.to())) {
            throw LedgerException.unprocessable("SAME_ACCOUNT", "Source and destination must differ");
        }

        List<Account> locked = accounts.lockInIdOrder(List.of(fromId, cmd.to()));
        Account from = find(locked, fromId);
        Account to = find(locked, cmd.to());
        // Non-owners get 404, not 403, so account ids can't be probed.
        if (cmd.kind() == Kind.TRANSFER && !caller.admin() && !from.getOwnerId().equals(caller.id())) {
            throw LedgerException.notFound("Account " + fromId);
        }
        if (!from.getCurrency().equals(cmd.currency()) || !to.getCurrency().equals(cmd.currency())) {
            throw LedgerException.unprocessable("CURRENCY_MISMATCH",
                    "Both accounts must be denominated in " + cmd.currency());
        }
        if (!from.canCover(cmd.amount())) {
            throw LedgerException.unprocessable("INSUFFICIENT_FUNDS", "Insufficient funds in account " + fromId);
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Postings.move(from, to, cmd.amount());
        LedgerTransaction tx = transactions.save(new LedgerTransaction(caller.id(), idempotencyKey, fingerprint,
                cmd.kind(), cmd.amount(), cmd.currency(), fromId, cmd.to(), cmd.reference(), now));

        appendEntry(tx.getId(), from, -cmd.amount(), now);
        appendEntry(tx.getId(), to, cmd.amount(), now);

        outbox.append(tx.getId(), EVENT_POSTED, Map.of(
                "transactionId", tx.getId(),
                "kind", cmd.kind(),
                "fromAccountId", fromId,
                "toAccountId", cmd.to(),
                "amount", cmd.amount(),
                "currency", cmd.currency(),
                "occurredAt", now.toString()));
        return new Posting(tx, false);
    }

    private void appendEntry(UUID txId, Account account, long amount, Instant at) {
        jdbc.sql("""
                INSERT INTO ledger_entries (transaction_id, account_id, amount, currency, balance_after, created_at)
                VALUES (?, ?, ?, ?, ?, ?)""")
                .params(txId, account.getId(), amount, account.getCurrency(), account.getBalance(), Timestamp.from(at))
                .update();
    }

    /** Find or create the funding account for a currency. Safe under concurrency via the partial unique index. */
    private UUID systemAccountFor(String currency) {
        jdbc.sql("""
                INSERT INTO accounts (id, owner_id, type, currency, name)
                VALUES (?, 'system', 'SYSTEM', ?, ?)
                ON CONFLICT (currency) WHERE type = 'SYSTEM' DO NOTHING""")
                .params(UUID.randomUUID(), currency, "Funding " + currency)
                .update();
        return jdbc.sql("SELECT id FROM accounts WHERE type = 'SYSTEM' AND currency = ?")
                .param(currency).query(UUID.class).single();
    }

    private static Account find(List<Account> locked, UUID id) {
        return locked.stream().filter(a -> a.getId().equals(id)).findFirst()
                .orElseThrow(() -> LedgerException.notFound("Account " + id));
    }

    private void count(Kind kind, String outcome) {
        meters.counter("ledger.postings", "kind", kind.name().toLowerCase(), "outcome", outcome).increment();
    }
}
