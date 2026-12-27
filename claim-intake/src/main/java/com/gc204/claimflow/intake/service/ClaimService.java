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

/**
 * Claim intake service.
 * <p>
 * Handles the creation of new insurance claims with idempotency guarantees.
 * Clients submit a claim together with an {@code Idempotency-Key}; the service
 * computes a SHA-256 hash of the request payload and stores it alongside the
 * claim. If the same idempotency key is reused, the previously stored claim is
 * returned without creating a duplicate, provided the payload hash matches.
 * A hash mismatch on a reused key indicates a genuine conflict and is rejected.
 * </p>
 */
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

    /**
     * Submit a new claim with idempotency protection.
     *
     * @param idempotencyKey client-supplied key used to detect duplicate submissions
     * @param request        the claim details to persist
     * @return a {@link ClaimSubmission} wrapping the stored {@link ClaimResponse}
     *         and a flag indicating whether this was a newly created claim
     *         ({@code true}) or a replay of an existing one ({@code false})
     * @throws ClaimValidationException if the idempotency key or any request field is invalid
     * @throws ClaimConflictException   if the same idempotency key is reused with a different payload
     */
    public ClaimSubmission submit(String idempotencyKey, ClaimRequest request) {
        validate(idempotencyKey, request);
        String payloadHash = hash(request);
        ClaimResponse existing = findByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            // Idempotency key already used -- return the stored claim if the payload matches.
            if (!payloadHash.equals(getPayloadHash(idempotencyKey))) {
                throw new ClaimConflictException();
            }
            return new ClaimSubmission(existing, false);
        }

        try {
            return new ClaimSubmission(claimWriter.insertClaim(idempotencyKey, payloadHash, request), true);
        } catch (DataIntegrityViolationException exception) {
            // Concurrent insert may have created the claim between our check and write.
            // Re-read and replay if the stored payload matches; otherwise it is a conflict.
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

    /**
     * Retrieve a claim by its internal UUID.
     *
     * @param id the claim identifier
     * @return the matching {@link ClaimResponse}
     * @throws ClaimNotFoundException if no claim exists with the given id
     */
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

    /**
     * Look up a previously stored claim by its idempotency key.
     *
     * @param idempotencyKey the client-supplied idempotency key
     * @return the stored {@link ClaimResponse}, or {@code null} if none exists
     */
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

    /**
     * Fetch the stored payload hash for a given idempotency key.
     *
     * @param idempotencyKey the client-supplied idempotency key
     * @return the SHA-256 hex hash stored with the claim
     */
    private String getPayloadHash(String idempotencyKey) {
        return jdbcTemplate.queryForObject(
                "SELECT payload_hash FROM claims WHERE idempotency_key = ?",
                String.class,
                idempotencyKey);
    }

    /**
     * Compute a SHA-256 hex digest of the serialized claim request.
     * Used to detect whether a reused idempotency key carries a different payload.
     *
     * @param request the claim request to hash
     * @return lowercase hex SHA-256 digest of the request
     * @throws IllegalStateException if serialization or digest computation fails
     */
    private String hash(ClaimRequest request) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(request);
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Could not hash claim request", exception);
        }
    }

    /**
     * Validate the idempotency key and all required claim request fields.
     *
     * @param idempotencyKey the client-supplied idempotency key (must be non-blank)
     * @param request        the claim request to validate
     * @throws ClaimValidationException on the first missing or invalid field
     */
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
