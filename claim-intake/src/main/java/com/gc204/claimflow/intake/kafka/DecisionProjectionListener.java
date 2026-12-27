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
public class DecisionProjectionListener {
    private static final String CONSUMER_NAME = "claim-intake-decisions";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public DecisionProjectionListener(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            id = "claim-intake-decisions",
            topics = {"claim.approved", "claim.denied"},
            groupId = "${spring.application.name}-decisions")
    @Transactional
    public void receive(String message) {
        JsonNode envelope = parse(message);
        UUID eventId = uuid(envelope, "eventId");
        UUID claimId = uuid(envelope, "claimId");
        String eventType = text(envelope, "eventType");
        JsonNode payload = envelope.path("payload");
        if (!payload.isObject()
                || !payload.hasNonNull("decisionId")
                || !payload.path("decisionId").isTextual()
                || !payload.hasNonNull("ruleTrace")
                || !payload.path("ruleTrace").isArray()) {
            throw new IllegalArgumentException("Decision event payload is invalid");
        }
        boolean approved = "claim.approved".equals(eventType);
        if (!approved && !"claim.denied".equals(eventType)) {
            throw new IllegalArgumentException("Unexpected decision event type: " + eventType);
        }
        String reasonCode = approved ? null : text(payload, "reasonCode");
        Long payableAmount = approved ? positiveLong(payload, "payableAmountCents") : null;
        String ruleTrace;
        try {
            ruleTrace = objectMapper.writeValueAsString(payload.get("ruleTrace"));
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Could not serialize decision ruleTrace", exception);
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
                SET decision_outcome = ?, reason_code = ?, rule_trace = ?::jsonb,
                    payable_amount_cents = ?, decided_at = ?
                WHERE claim_id = ?
                """,
                approved ? "APPROVED" : "DENIED",
                reasonCode,
                ruleTrace,
                payableAmount,
                Timestamp.from(Instant.now()),
                claimId);
        if (updated != 1) {
            throw new IllegalStateException("Decision event refers to an unknown claim: " + claimId);
        }
    }

    private JsonNode parse(String message) {
        try {
            JsonNode envelope = objectMapper.readTree(message);
            if (envelope == null || !envelope.isObject()) {
                throw new IllegalArgumentException("Decision envelope must be a JSON object");
            }
            if (!envelope.path("eventVersion").canConvertToInt()
                    || envelope.path("eventVersion").asInt() != 1) {
                throw new IllegalArgumentException("Decision eventVersion must be 1");
            }
            return envelope;
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Decision event is not valid JSON", exception);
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
