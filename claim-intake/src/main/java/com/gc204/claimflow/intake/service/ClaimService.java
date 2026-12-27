package com.gc204.claimflow.intake.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.gc204.claimflow.intake.api.ClaimRequest;
import com.gc204.claimflow.intake.api.ClaimResponse;
import com.gc204.claimflow.intake.api.ClaimSubmission;
import com.gc204.claimflow.intake.exception.ClaimConflictException;
import com.gc204.claimflow.intake.exception.ClaimNotFoundException;
import com.gc204.claimflow.intake.exception.ClaimValidationException;

@Service
public class ClaimService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ClaimWriter claimWriter;

    public ClaimService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, ClaimWriter claimWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.claimWriter = claimWriter;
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
            return new ClaimSubmission(claimWriter.insertClaim(idempotencyKey, payloadHash, request), true);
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
