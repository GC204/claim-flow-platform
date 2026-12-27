package com.gc204.claimflow.intake.service;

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
import com.gc204.claimflow.intake.api.ClaimRequest;
import com.gc204.claimflow.intake.api.ClaimResponse;

@Service
public class ClaimWriter {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public ClaimWriter(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public ClaimResponse insertClaim(String idempotencyKey, String payloadHash, ClaimRequest request) {
        UUID claimId = UUID.randomUUID();
        Instant createdAt = Instant.now();

        jdbcTemplate.update(
                """
                INSERT INTO claims (
                    id, idempotency_key, payload_hash, policy_number, claimant_name,
                    incident_date, claimed_amount_cents, description, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                claimId,
                idempotencyKey,
                payloadHash,
                request.getPolicyNumber(),
                request.getClaimantName(),
                request.getIncidentDate(),
                request.getClaimedAmountCents(),
                request.getDescription(),
                Timestamp.from(createdAt));

        jdbcTemplate.update(
                """
                INSERT INTO claim_view (
                    claim_id, policy_number, claimant_name, incident_date,
                    claimed_amount_cents, description, received_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                claimId,
                request.getPolicyNumber(),
                request.getClaimantName(),
                request.getIncidentDate(),
                request.getClaimedAmountCents(),
                request.getDescription(),
                Timestamp.from(createdAt));

        UUID eventId = UUID.randomUUID();
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", "claim.received");
        envelope.put("eventVersion", 1);
        envelope.put("occurredAt", createdAt.toString());
        envelope.put("claimId", claimId.toString());
        envelope.put("correlationId", idempotencyKey);
        envelope.put("payload", Map.of(
                "policyNumber", request.getPolicyNumber(),
                "claimantName", request.getClaimantName(),
                "incidentDate", request.getIncidentDate().toString(),
                "claimedAmountCents", request.getClaimedAmountCents(),
                "description", request.getDescription()));

        try {
            jdbcTemplate.update(
                    """
                    INSERT INTO outbox (
                        id, event_id, aggregate_id, event_type, payload, created_at
                    ) VALUES (?, ?, ?, ?, ?::jsonb, ?)
                    """,
                    UUID.randomUUID(),
                    eventId,
                    claimId,
                    "claim.received",
                    objectMapper.writeValueAsString(envelope),
                    Timestamp.from(createdAt));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not create claim.received envelope", exception);
        }

        return new ClaimResponse(
                claimId,
                request.getPolicyNumber(),
                request.getClaimantName(),
                request.getIncidentDate(),
                request.getClaimedAmountCents(),
                request.getDescription(),
                createdAt);
    }
}
