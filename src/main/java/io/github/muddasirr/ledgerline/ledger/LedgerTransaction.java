package io.github.muddasirr.ledgerline.ledger;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import org.springframework.data.domain.Persistable;

/** Header row for one balanced posting. Its entries live in the partitioned ledger_entries table. */
@Entity
@Table(name = "ledger_transactions")
public class LedgerTransaction implements Persistable<UUID> {

    @Id
    private UUID id;
    @Column(name = "client_id")
    private String clientId;
    @Column(name = "idempotency_key")
    private String idempotencyKey;
    @Column(name = "request_hash")
    private String requestHash;
    @Enumerated(EnumType.STRING)
    private Kind kind;
    private long amount;
    private String currency;
    @Column(name = "from_account_id")
    private UUID fromAccountId;
    @Column(name = "to_account_id")
    private UUID toAccountId;
    private String reference;
    @Column(name = "created_at")
    private Instant createdAt;
    @Transient
    private boolean isNew;

    protected LedgerTransaction() {}

    LedgerTransaction(String clientId, String idempotencyKey, String requestHash, Kind kind, long amount,
                      String currency, UUID from, UUID to, String reference, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.clientId = clientId;
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.kind = kind;
        this.amount = amount;
        this.currency = currency;
        this.fromAccountId = from;
        this.toAccountId = to;
        this.reference = reference;
        this.createdAt = createdAt;
        this.isNew = true;
    }

    @Override public UUID getId() { return id; }
    @Override public boolean isNew() { return isNew; }
    @PostLoad @PostPersist void markPersisted() { isNew = false; }

    public String getRequestHash() { return requestHash; }
    public Kind getKind() { return kind; }
    public long getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public UUID getFromAccountId() { return fromAccountId; }
    public UUID getToAccountId() { return toAccountId; }
    public String getReference() { return reference; }
    public Instant getCreatedAt() { return createdAt; }
}
