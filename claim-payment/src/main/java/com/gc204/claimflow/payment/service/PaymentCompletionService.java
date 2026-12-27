package com.gc204.claimflow.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.gc204.claimflow.payment.model.LedgerEntry;
import com.gc204.claimflow.payment.model.PaymentRecord;

@Service
public class PaymentCompletionService {
    private static final String CONSUMER_NAME = "claim-payment";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public PaymentCompletionService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public boolean complete(PaymentRecord payment, LedgerEntry ledgerEntry, UUID eventId) {
        if (!ledgerEntry.paymentId().equals(payment.id())
                || !ledgerEntry.reference().equals(payment.ledgerRef())
                || ledgerEntry.amountCents() != payment.amountCents()) {
            throw new IllegalStateException("Ledger entry does not match the reserved payment");
        }

        Instant completedAt = Instant.now();
        int updated = jdbcTemplate.update(
                """
                UPDATE payments
                SET status = 'COMPLETED', completed_at = ?
                WHERE id = ? AND status = 'PENDING'
                """,
                Timestamp.from(completedAt),
                payment.id());
        if (updated == 0) {
            return false;
        }

        jdbcTemplate.update(
                """
                INSERT INTO inbox (consumer_name, event_id, processed_at)
                VALUES (?, ?, ?)
                ON CONFLICT (consumer_name, event_id) DO NOTHING
                """,
                CONSUMER_NAME,
                eventId,
                Timestamp.from(completedAt));

        UUID completedEventId = UUID.randomUUID();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("paymentId", payment.id().toString());
        payload.put("ledgerRef", ledgerEntry.reference());
        payload.put("amountCents", payment.amountCents());

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", completedEventId.toString());
        envelope.put("eventType", "payment.completed");
        envelope.put("eventVersion", 1);
        envelope.put("occurredAt", completedAt.toString());
        envelope.put("claimId", payment.claimId().toString());
        envelope.put("correlationId", payment.correlationId());
        envelope.put("payload", payload);

        jdbcTemplate.update(
                """
                INSERT INTO outbox (id, event_id, aggregate_id, event_type, payload, created_at)
                VALUES (?, ?, ?, 'payment.completed', ?::jsonb, ?)
                """,
                UUID.randomUUID(),
                completedEventId,
                payment.claimId(),
                writeJson(envelope),
                Timestamp.from(completedAt));
        return true;
    }

    @Transactional
    public void acknowledgeCompleted(PaymentRecord payment, UUID eventId) {
        if (!"COMPLETED".equals(payment.status())) {
            throw new IllegalStateException("Cannot acknowledge an event for an incomplete payment");
        }
        jdbcTemplate.update(
                """
                INSERT INTO inbox (consumer_name, event_id, processed_at)
                VALUES (?, ?, ?)
                ON CONFLICT (consumer_name, event_id) DO NOTHING
                """,
                CONSUMER_NAME,
                eventId,
                Timestamp.from(Instant.now()));
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize payment.completed event", exception);
        }
    }
}
