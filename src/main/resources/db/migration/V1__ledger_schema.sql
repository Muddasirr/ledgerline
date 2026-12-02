-- Accounts hold a denormalised balance that is only ever changed in the same
-- transaction that appends ledger entries, so it can always be re-derived
-- (and is, by the reconciliation job).
CREATE TABLE accounts (
    id          uuid PRIMARY KEY,
    owner_id    text        NOT NULL,
    type        text        NOT NULL CHECK (type IN ('USER', 'SYSTEM')),
    currency    varchar(3)  NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    balance     bigint      NOT NULL DEFAULT 0,
    name        text        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    -- user accounts can never be overdrawn, enforced by the database as well as the service
    CONSTRAINT user_accounts_non_negative CHECK (type = 'SYSTEM' OR balance >= 0)
);
CREATE INDEX accounts_owner_idx ON accounts (owner_id);
-- one funding (system) account per currency
CREATE UNIQUE INDEX system_account_per_currency ON accounts (currency) WHERE type = 'SYSTEM';

CREATE TABLE ledger_transactions (
    id               uuid PRIMARY KEY,
    client_id        text        NOT NULL,
    idempotency_key  text        NOT NULL,
    request_hash     text        NOT NULL,
    kind             text        NOT NULL CHECK (kind IN ('TRANSFER', 'DEPOSIT')),
    amount           bigint      NOT NULL CHECK (amount > 0),
    currency         varchar(3)     NOT NULL,
    from_account_id  uuid        NOT NULL REFERENCES accounts (id),
    to_account_id    uuid        NOT NULL REFERENCES accounts (id),
    reference        text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT idempotency_unique UNIQUE (client_id, idempotency_key)
);

-- Append-only, immutable entries. Range-partitioned by month: statements are
-- always queried by account + time window, so the planner prunes to the
-- partitions in the window, and old months can be detached/archived cheaply.
CREATE SEQUENCE ledger_entry_seq INCREMENT BY 50;
CREATE TABLE ledger_entries (
    id              bigint      NOT NULL DEFAULT nextval('ledger_entry_seq'),
    transaction_id  uuid        NOT NULL,
    account_id      uuid        NOT NULL,
    amount          bigint      NOT NULL CHECK (amount <> 0),
    currency        varchar(3)     NOT NULL,
    balance_after   bigint      NOT NULL,
    created_at      timestamptz NOT NULL,
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);
CREATE INDEX ledger_entries_account_time_idx ON ledger_entries (account_id, created_at, id);
CREATE INDEX ledger_entries_tx_idx ON ledger_entries (transaction_id);
-- safety net: rows for months without a partition land here and are moved out
-- by the partition maintenance job before that month's partition is attached
CREATE TABLE ledger_entries_default PARTITION OF ledger_entries DEFAULT;

-- Transactional outbox: written in the same DB transaction as the ledger
-- change, relayed to Kafka afterwards. No dual-write, no lost events.
CREATE TABLE outbox_events (
    id             uuid PRIMARY KEY,
    aggregate_id   uuid        NOT NULL,
    event_type     text        NOT NULL,
    payload        jsonb       NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now(),
    published_at   timestamptz
);
CREATE INDEX outbox_unpublished_idx ON outbox_events (created_at) WHERE published_at IS NULL;

-- Read model built by the Kafka consumer, plus its dedupe table
CREATE TABLE processed_events (
    event_id      uuid PRIMARY KEY,
    processed_at  timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE daily_volumes (
    account_id   uuid    NOT NULL,
    day          date    NOT NULL,
    debits       bigint  NOT NULL DEFAULT 0,
    credits      bigint  NOT NULL DEFAULT 0,
    tx_count     integer NOT NULL DEFAULT 0,
    PRIMARY KEY (account_id, day)
);
