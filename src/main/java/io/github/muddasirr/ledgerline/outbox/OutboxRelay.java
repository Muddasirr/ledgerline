package io.github.muddasirr.ledgerline.outbox;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import io.github.muddasirr.ledgerline.LedgerProperties;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Relays committed outbox rows to Kafka.
 *
 * <p>Rows are claimed with {@code FOR UPDATE SKIP LOCKED}, so any number of replicas can run the
 * relay without double-claiming a batch. Each row is acknowledged by Kafka before it is marked
 * published, giving at-least-once delivery; consumers dedupe on {@code eventId}. Events are keyed
 * by transaction id, so retries of one event stay on one partition.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 200;

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final String topic;
    private final AtomicLong pending = new AtomicLong();

    public OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
                       LedgerProperties props, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tx = tx;
        this.topic = props.kafka().topic();
        Gauge.builder("ledger.outbox.pending", pending, AtomicLong::get)
                .description("Outbox events not yet acknowledged by Kafka")
                .register(meters);
    }

    record Row(UUID id, UUID aggregateId, String eventType, String payload) {}

    @Scheduled(fixedDelayString = "${ledgerline.outbox.poll-interval:500ms}")
    public void relay() {
        try {
            int sent;
            do {
                sent = tx.execute(status -> relayBatch());
            } while (sent == BATCH);
            pending.set(jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
                    .query(Long.class).single());
        } catch (RuntimeException e) {
            log.warn("Outbox relay failed, will retry: {}", e.getMessage());
        }
    }

    private int relayBatch() {
        List<Row> rows = jdbc.sql("""
                SELECT id, aggregate_id, event_type, payload::text AS payload
                FROM outbox_events
                WHERE published_at IS NULL
                ORDER BY created_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED""")
                .param(BATCH).query(Row.class).list();
        if (rows.isEmpty()) {
            return 0;
        }
        var futures = rows.stream().map(row -> {
            var record = new ProducerRecord<>(topic, row.aggregateId().toString(), row.payload());
            record.headers().add("event-type", row.eventType().getBytes());
            return kafka.send(record);
        }).toList();
        try {
            for (var f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException | TimeoutException e) {
            // roll back: nothing is marked published, the whole batch is retried
            throw new IllegalStateException("Kafka did not acknowledge the batch", e);
        }
        jdbc.sql("UPDATE outbox_events SET published_at = now() WHERE id = ANY(?)")
                .param(rows.stream().map(Row::id).toArray(UUID[]::new))
                .update();
        return rows.size();
    }
}
