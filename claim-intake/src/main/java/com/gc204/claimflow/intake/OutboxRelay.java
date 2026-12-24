package com.gc204.claimflow.intake;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OutboxRelay {
    private final JdbcTemplate jdbcTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public OutboxRelay(JdbcTemplate jdbcTemplate, KafkaTemplate<String, String> kafkaTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Scheduled(fixedDelayString = "${claimflow.outbox.fixed-delay-ms:1000}")
    public void relayPending() {
        publishPending();
    }

    @Transactional
    void publishPending() {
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
                kafkaTemplate.send("claim.received", row.aggregateId().toString(), row.payload()).get();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while publishing claim.received", exception);
            } catch (java.util.concurrent.ExecutionException exception) {
                throw new IllegalStateException("Could not publish claim.received", exception);
            }
            jdbcTemplate.update(
                    "UPDATE outbox SET published_at = ? WHERE id = ? AND published_at IS NULL",
                    Timestamp.from(java.time.Instant.now()),
                    row.id());
        }
    }

    private record OutboxRow(UUID id, UUID aggregateId, String payload) {
    }
}
