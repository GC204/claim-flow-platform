package com.gc204.claimflow.intake;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ClaimService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public ClaimService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public ClaimSubmission submit(String idempotencyKey, ClaimRequest request) {
        validate(idempotencyKey, request);
        String payloadHash = hash(request);
        ClaimResponse existing = findByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            if (!payloadHash.equals(getPayloadHash(idempotencyKey))) {
                throw new ClaimConflictException();
            }
            return new ClaimSubmission(existing, false);
        }

        try {
            return new ClaimSubmission(insertClaim(idempotencyKey, payloadHash, request), true);
        } catch (DataIntegrityViolationException exception) {
            ClaimResponse replay = findByIdempotencyKey(idempotencyKey);
            if (replay == null) {
                throw exception;
            }
            if (!payloadHash.equals(getPayloadHash(idempotencyKey))) {
                throw new ClaimConflictException();
            }
            return new ClaimSubmission(replay, false);
        }
    }

    public ClaimResponse getClaim(UUID id) {
        try {
            return jdbcTemplate.queryForObject(
                    """
                    SELECT id, policy_number, claimant_name, incident_date,
                           claimed_amount_cents, description, created_at
                    FROM claims WHERE id = ?
                    """,
                    (rs, rowNum) -> new ClaimResponse(
                            rs.getObject("id", UUID.class),
                            rs.getString("policy_number"),
                            rs.getString("claimant_name"),
                            rs.getObject("incident_date", LocalDate.class),
                            rs.getLong("claimed_amount_cents"),
                            rs.getString("description"),
                            rs.getTimestamp("created_at").toInstant()),
                    id);
        } catch (EmptyResultDataAccessException exception) {
            throw new ClaimNotFoundException(id);
        }
    }

    @Transactional
    ClaimResponse insertClaim(String idempotencyKey, String payloadHash, ClaimRequest request) {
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

    private ClaimResponse findByIdempotencyKey(String idempotencyKey) {
        try {
            return jdbcTemplate.queryForObject(
                    """
                    SELECT id, policy_number, claimant_name, incident_date,
                           claimed_amount_cents, description, created_at
                    FROM claims WHERE idempotency_key = ?
                    """,
                    (rs, rowNum) -> new ClaimResponse(
                            rs.getObject("id", UUID.class),
                            rs.getString("policy_number"),
                            rs.getString("claimant_name"),
                            rs.getObject("incident_date", LocalDate.class),
                            rs.getLong("claimed_amount_cents"),
                            rs.getString("description"),
                            rs.getTimestamp("created_at").toInstant()),
                    idempotencyKey);
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private String getPayloadHash(String idempotencyKey) {
        return jdbcTemplate.queryForObject(
                "SELECT payload_hash FROM claims WHERE idempotency_key = ?",
                String.class,
                idempotencyKey);
    }

    private String hash(ClaimRequest request) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(request);
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Could not hash claim request", exception);
        }
    }

    private void validate(String idempotencyKey, ClaimRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ClaimValidationException("Idempotency-Key is required");
        }
        if (request.getPolicyNumber() == null || request.getPolicyNumber().isBlank()) {
            throw new ClaimValidationException("policyNumber is required");
        }
        if (request.getClaimantName() == null || request.getClaimantName().isBlank()) {
            throw new ClaimValidationException("claimantName is required");
        }
        if (request.getIncidentDate() == null) {
            throw new ClaimValidationException("incidentDate is required");
        }
        if (request.getClaimedAmountCents() <= 0) {
            throw new ClaimValidationException("claimedAmountCents must be positive");
        }
        if (request.getDescription() == null || request.getDescription().isBlank()) {
            throw new ClaimValidationException("description is required");
        }
    }
}
