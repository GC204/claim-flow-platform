package com.gc204.claimflow.intake.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PaymentProjectionListener {
    private static final String CONSUMER_NAME = "claim-intake-payments";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public PaymentProjectionListener(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            id = "claim-intake-payments",
            topics = "payment.completed",
            groupId = "${spring.application.name}-payments")
    @Transactional
    public void receive(String message) {
        JsonNode envelope = parse(message);
        UUID eventId = uuid(envelope, "eventId");
        UUID claimId = uuid(envelope, "claimId");
        String eventType = text(envelope, "eventType");
        if (!"payment.completed".equals(eventType)) {
            throw new IllegalArgumentException("eventType must be payment.completed");
        }
        JsonNode payload = envelope.path("payload");
        if (!payload.isObject()) {
            throw new IllegalArgumentException("Payment event payload must be an object");
        }
        UUID paymentId = uuid(payload, "paymentId");
        String ledgerRef = text(payload, "ledgerRef");
        positiveLong(payload, "amountCents");
        Instant paidAt;
        try {
            paidAt = Instant.parse(text(envelope, "occurredAt"));
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("occurredAt must be an ISO instant", exception);
        }

        int inboxInserted = jdbcTemplate.update(
                """
                INSERT INTO inbox (consumer_name, event_id, processed_at)
                VALUES (?, ?, ?)
                ON CONFLICT (consumer_name, event_id) DO NOTHING
                """,
                CONSUMER_NAME,
                eventId,
                Timestamp.from(Instant.now()));
        if (inboxInserted == 0) {
            return;
        }

        int updated = jdbcTemplate.update(
                """
                UPDATE claim_view
                SET payment_id = ?, payment_status = 'COMPLETED', ledger_ref = ?, paid_at = ?
                WHERE claim_id = ?
                """,
                paymentId,
                ledgerRef,
                Timestamp.from(paidAt),
                claimId);
        if (updated != 1) {
            throw new IllegalStateException("Payment event refers to an unknown claim: " + claimId);
        }
    }

    private JsonNode parse(String message) {
        try {
            JsonNode envelope = objectMapper.readTree(message);
            if (envelope == null || !envelope.isObject()) {
                throw new IllegalArgumentException("Payment envelope must be a JSON object");
            }
            if (!envelope.path("eventVersion").canConvertToInt()
                    || envelope.path("eventVersion").asInt() != 1) {
                throw new IllegalArgumentException("Payment eventVersion must be 1");
            }
            return envelope;
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Payment event is not valid JSON", exception);
        }
    }

    private UUID uuid(JsonNode node, String field) {
        try {
            return UUID.fromString(text(node, field));
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException(field + " must be a UUID", exception);
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.asText();
    }

    private long positiveLong(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() <= 0) {
            throw new IllegalArgumentException(field + " must be a positive integer");
        }
        return value.asLong();
    }
}
