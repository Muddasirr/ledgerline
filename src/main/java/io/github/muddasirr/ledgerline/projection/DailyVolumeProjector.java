package io.github.muddasirr.ledgerline.projection;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Kafka consumer that builds a per-account daily volume read model from ledger events.
 *
 * <p>Delivery is at-least-once, so the handler is idempotent: the event id is claimed in
 * {@code processed_events} in the same transaction as the projection update. A redelivered
 * event inserts nothing and is skipped. Failures retry with backoff, then go to the DLT
 * (see {@code KafkaConfig}).
 */
@Component
public class DailyVolumeProjector {

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public DailyVolumeProjector(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @KafkaListener(topics = "${ledgerline.kafka.topic}", groupId = "ledgerline-daily-volume")
    @Transactional
    public void on(ConsumerRecord<String, String> record) throws Exception {
        JsonNode event = mapper.readTree(record.value());
        UUID eventId = UUID.fromString(event.required("eventId").asText());
        int claimed = jdbc.sql("INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING")
                .param(eventId).update();
        if (claimed == 0) {
            return;
        }
        long amount = event.required("amount").asLong();
        LocalDate day = LocalDate.ofInstant(Instant.parse(event.required("occurredAt").asText()), ZoneOffset.UTC);
        upsert(UUID.fromString(event.required("fromAccountId").asText()), day, amount, 0);
        upsert(UUID.fromString(event.required("toAccountId").asText()), day, 0, amount);
    }

    private void upsert(UUID account, LocalDate day, long debit, long credit) {
        jdbc.sql("""
                INSERT INTO daily_volumes (account_id, day, debits, credits, tx_count) VALUES (?, ?, ?, ?, 1)
                ON CONFLICT (account_id, day) DO UPDATE SET
                    debits = daily_volumes.debits + EXCLUDED.debits,
                    credits = daily_volumes.credits + EXCLUDED.credits,
                    tx_count = daily_volumes.tx_count + 1""")
                .params(account, day, debit, credit).update();
    }
}
