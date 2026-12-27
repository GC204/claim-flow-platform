package com.gc204.claimflow.payment.kafka;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PaymentOutboxRelay {
    private final JdbcTemplate jdbcTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public PaymentOutboxRelay(JdbcTemplate jdbcTemplate, KafkaTemplate<String, String> kafkaTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Scheduled(fixedDelayString = "${claimflow.outbox.fixed-delay-ms:1000}")
    @Transactional
    public void relayPending() {
        List<OutboxRow> rows = jdbcTemplate.query(
                """
                SELECT id, aggregate_id, payload
                FROM outbox
                WHERE published_at IS NULL
                ORDER BY created_at
                FOR UPDATE SKIP LOCKED
                LIMIT 20
                """,
                (rs, rowNum) -> new OutboxRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("payload")));

        for (OutboxRow row : rows) {
            try {
                kafkaTemplate.send("payment.completed", row.aggregateId().toString(), row.payload()).get();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while publishing payment.completed", exception);
            } catch (ExecutionException exception) {
                throw new IllegalStateException("Could not publish payment.completed", exception);
            }
            jdbcTemplate.update(
                    "UPDATE outbox SET published_at = ? WHERE id = ? AND published_at IS NULL",
                    Timestamp.from(Instant.now()),
                    row.id());
        }
    }

    private record OutboxRow(UUID id, UUID aggregateId, String payload) {
    }
}
