# ledgerline

**A double-entry payments ledger API in Spring Boot.** Money can't be created, lost, overdrawn or moved twice, and the system proves it.

Java 21 · Spring Boot 3.5 · PostgreSQL (range-partitioned) · Kafka · Redis · OAuth2/JWT · Micrometer + Prometheus · OpenTelemetry · Testcontainers · Docker · Helm

```mermaid
flowchart LR
  C[Client] -- JWT + Idempotency-Key --> API[Spring Boot API]
  API -- token bucket, idempotency lock --> R[(Redis)]
  API -- "one DB transaction:<br/>lock accounts, update balances,<br/>append entries, write outbox" --> PG[(PostgreSQL<br/>ledger_entries partitioned by month)]
  PG -- "FOR UPDATE SKIP LOCKED" --> RELAY[Outbox relay]
  RELAY -- acks=all --> K[[Kafka: ledger.transactions]]
  K --> P[Idempotent consumer] -- daily volumes --> PG
  K -. after retries .-> DLT[[ledger.transactions-dlt]]
  API -- metrics --> PROM[Prometheus/Grafana]
  API -- traces --> OTEL[OTLP / Jaeger]
```

## The guarantees, and how each one is enforced

| Guarantee | Mechanism |
|---|---|
| **Every transfer balances** | Each posting writes two immutable entries (`-amount`, `+amount`) in the same transaction as the balance update. A reconciliation job re-derives every balance from the entries and checks every transaction sums to zero. Any mismatch becomes a `ledger_reconciliation_mismatches` metric with an alert rule. |
| **No overdrafts, even under concurrency** | Both accounts are locked with `SELECT … FOR UPDATE` before the balance check. A `CHECK (balance >= 0)` constraint on user accounts backs this up in the database. Tested with 40 parallel transfers against a balance that covers exactly 30. |
| **No deadlocks** | Accounts are always locked **in id order**, so `A→B` and `B→A` queue instead of deadlocking. Tested with 60 opposing transfers. |
| **Retries never move money twice** | `Idempotency-Key` header, required. A Redis lock (compare-and-delete release via Lua) turns concurrent duplicates into an immediate `409`. The source of truth is `UNIQUE (client_id, idempotency_key)` plus a request hash in Postgres: a retry returns the original response with `Idempotent-Replayed: true`, and the same key with a different body is a `422`. Tested with 20 racing duplicates. |
| **Events are never lost or double-counted** | **Transactional outbox**: the event row commits with the ledger change, so there's no dual write. The relay claims rows with `FOR UPDATE SKIP LOCKED` (safe with many replicas) and marks them published only after Kafka acks (`acks=all`, idempotent producer). The consumer claims each `eventId` in `processed_events` in the same transaction as its update, so redeliveries are no-ops. Failures retry with exponential backoff, then go to a **dead-letter topic**. |
| **History stays fast as it grows** | `ledger_entries` is **range-partitioned by month** (native Postgres partitioning, Flyway-managed). A scheduled job creates partitions ahead of time under an advisory lock. If rows ever land in the DEFAULT partition, they're moved into the new partition in the same transaction before `ATTACH`. Statements always filter by time window, so the planner prunes to the relevant months; a test asserts this against `EXPLAIN`. Statements use keyset pagination on `(created_at, id)`, never `OFFSET`. |
| **Fair use** | Per-client token bucket in Redis as an atomic Lua script, using Redis's clock so replicas agree. Returns `429` with `Retry-After` and `RateLimit-*` headers. |

## API

All endpoints need a JWT. Scopes: `ledger:read` for GETs, `ledger:write` to open accounts and transfer, `ledger:admin` for deposits and ops. Amounts are integer minor units (paisa/cents); there is no floating point anywhere. Errors are RFC 9457 problem details with a stable `code`. OpenAPI UI is at `/swagger-ui.html`.

| Method | Path | |
|---|---|---|
| POST | `/api/v1/accounts` | open an account `{currency, name}` |
| GET | `/api/v1/accounts`, `/api/v1/accounts/{id}` | your accounts / balance |
| POST | `/api/v1/transfers` | `Idempotency-Key` + `{fromAccountId, toAccountId, amount, currency, reference}` |
| POST | `/api/v1/deposits` | admin: fund an account from the currency's system account |
| GET | `/api/v1/accounts/{id}/statement?from&to&limit&cursor` | keyset-paginated, partition-pruned |
| GET | `/api/v1/accounts/{id}/daily-volumes` | read model built from Kafka |
| POST | `/api/v1/admin/reconciliation` | run the invariant checks now |
| GET | `/api/v1/admin/partitions` | current partitions |

Non-owners get `404`, not `403`, so account ids can't be probed.

## Auth

The service is an **OAuth2 resource server**. In production you set `spring.security.oauth2.resourceserver.jwt.issuer-uri` (Keycloak, Auth0, Cognito…), and tokens are validated against that issuer's JWKS. With no issuer configured it generates a local RSA key, publishes it at `/oauth2/jwks`, and (only when `LEDGERLINE_DEV_TOKENS=true`) issues demo tokens at `/dev/token`.

## Observability

- **Metrics** (Micrometer → `/actuator/prometheus`): `ledger_postings_total{kind,outcome}` (posted / replayed / insufficient_funds / …), `ledger_outbox_pending`, `ledger_reconciliation_mismatches`, and HTTP latency histograms. Alert rules are in `ops/alerts.yml`.
- **Tracing** (Micrometer Tracing → OpenTelemetry OTLP): Kafka observation is on, so one trace covers request → outbox relay → Kafka → consumer.
- **Logs**: structured ECS JSON in containers. Liveness and readiness probes are exposed for Kubernetes.

## Run it

```bash
docker compose up --build
# Swagger: http://localhost:8080/swagger-ui.html · Grafana: :3000 · Jaeger: :16686 · Prometheus: :9090

TOKEN=$(curl -s -XPOST localhost:8080/dev/token -H 'content-type: application/json' \
  -d '{"subject":"alice","scopes":["ledger:read","ledger:write"]}' | jq -r .access_token)
curl -XPOST localhost:8080/api/v1/accounts -H "authorization: Bearer $TOKEN" \
  -H 'content-type: application/json' -d '{"currency":"PKR","name":"Main"}'
```

## Tests

`./mvnw verify` runs 23 integration tests against **real Postgres, Redis and Kafka** (Testcontainers, singleton containers shared across the suite). They cover:
- concurrency: overdraft races, opposing transfers, racing duplicate idempotency keys
- partition creation, rescue of rows stranded in DEFAULT, and partition pruning checked against `EXPLAIN`
- outbox → Kafka → projection end to end, and redelivery dedupe
- reconciliation catching a tampered balance
- JWT scopes and ownership, rate limiting, validation, and cursor pagination

## Deploy

`helm/ledgerline`: Deployment with startup, liveness and readiness probes, graceful shutdown, non-root user and a read-only root filesystem, plus HPA, PodDisruptionBudget and an optional Prometheus `ServiceMonitor`. CI (GitHub Actions) runs the test suite, lints the chart and builds the layered Docker image.
