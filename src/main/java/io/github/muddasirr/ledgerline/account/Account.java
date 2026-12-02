package io.github.muddasirr.ledgerline.account;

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

@Entity
@Table(name = "accounts")
public class Account implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "owner_id", nullable = false)
    private String ownerId;

    @Enumerated(EnumType.STRING)
    private AccountType type;

    private String currency;

    private long balance;

    private String name;

    @Column(name = "created_at")
    private Instant createdAt;

    @Transient
    private boolean isNew;

    protected Account() {}

    public static Account open(String ownerId, String currency, String name, Instant now) {
        Account a = new Account();
        a.id = UUID.randomUUID();
        a.ownerId = ownerId;
        a.type = AccountType.USER;
        a.currency = currency;
        a.name = name;
        a.createdAt = now;
        a.isNew = true;
        return a;
    }

    void debit(long amount) { balance -= amount; }

    void credit(long amount) { balance += amount; }

    public boolean canCover(long amount) { return type == AccountType.SYSTEM || balance >= amount; }

    @Override public UUID getId() { return id; }

    @Override public boolean isNew() { return isNew; }

    @PostLoad
    @PostPersist
    void markPersisted() { isNew = false; }

    public String getOwnerId() { return ownerId; }

    public AccountType getType() { return type; }

    public String getCurrency() { return currency; }

    public long getBalance() { return balance; }

    public String getName() { return name; }

    public Instant getCreatedAt() { return createdAt; }
}
