package com.gc204.claimflow.intake.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import com.gc204.claimflow.intake.api.ClaimListItem;
import com.gc204.claimflow.intake.api.ClaimTimelineResponse;
import com.gc204.claimflow.intake.exception.ClaimNotFoundException;

@Service
public class ClaimReadService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClaimReadService.class);
    private static final String TIMELINE_CACHE_PREFIX = "claimflow:timeline:";
    private static final Duration TIMELINE_CACHE_TTL = Duration.ofMinutes(5);
    private static final String CLAIM_VIEW_COLUMNS = """
            SELECT claim_id, policy_number, claimant_name, incident_date,
                   claimed_amount_cents, description, received_at, decision_outcome,
                   reason_code, rule_trace::text AS rule_trace, payable_amount_cents,
                   decided_at, payment_id, payment_status, ledger_ref, paid_at
            FROM claim_view
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final RowMapper<ClaimListItem> claimRowMapper = this::mapClaimListItem;

    public ClaimReadService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public List<ClaimListItem> listClaims() {
        return jdbcTemplate.query(
                CLAIM_VIEW_COLUMNS + " ORDER BY received_at DESC, claim_id DESC",
                claimRowMapper);
    }

    public ClaimTimelineResponse getTimeline(UUID claimId) {
        String cacheKey = TIMELINE_CACHE_PREFIX + claimId;
        try {
            String cached = redisTemplate.opsForValue().get(cacheKey);
            if (cached != null) {
                try {
                    return objectMapper.readValue(cached, ClaimTimelineResponse.class);
                } catch (JsonProcessingException exception) {
                    LOGGER.warn("Ignoring malformed cached timeline for claim {}", claimId, exception);
                }
            }
        } catch (DataAccessException exception) {
            LOGGER.warn("Could not read cached timeline for claim {}; loading from claim_view", claimId, exception);
        }

        ClaimListItem claim = findClaim(claimId);
        ClaimTimelineResponse response = toTimeline(claim);
        if (isTerminal(response)) {
            try {
                redisTemplate.opsForValue().set(
                        cacheKey,
                        objectMapper.writeValueAsString(response),
                        TIMELINE_CACHE_TTL);
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Could not serialize claim timeline for caching", exception);
            } catch (DataAccessException exception) {
                LOGGER.warn("Could not cache timeline for claim {}", claimId, exception);
            }
        }
        return response;
    }

    private boolean isTerminal(ClaimTimelineResponse response) {
        return "DENIED".equals(response.claim().decisionOutcome())
                || "COMPLETED".equals(response.claim().paymentStatus());
    }

    private ClaimListItem findClaim(UUID claimId) {
        try {
            return jdbcTemplate.queryForObject(
                    CLAIM_VIEW_COLUMNS + " WHERE claim_id = ?",
                    claimRowMapper,
                    claimId);
        } catch (EmptyResultDataAccessException exception) {
            throw new ClaimNotFoundException(claimId);
        }
    }

    private ClaimTimelineResponse toTimeline(ClaimListItem claim) {
        ClaimTimelineResponse.Decision decision = claim.decisionOutcome() == null
                ? null
                : new ClaimTimelineResponse.Decision(
                        claim.decisionOutcome(),
                        claim.reasonCode(),
                        claim.ruleTrace(),
                        claim.payableAmountCents(),
                        claim.decidedAt());
        ClaimTimelineResponse.Payment payment = claim.paymentStatus() == null
                ? null
                : new ClaimTimelineResponse.Payment(
                        claim.paymentId(),
                        claim.paymentStatus(),
                        claim.ledgerRef(),
                        claim.payableAmountCents(),
                        claim.paidAt());
        return new ClaimTimelineResponse(claim, claim.receivedAt(), decision, payment);
    }

    private ClaimListItem mapClaimListItem(ResultSet rs, int rowNum) throws SQLException {
        return new ClaimListItem(
                rs.getObject("claim_id", UUID.class),
                rs.getString("policy_number"),
                rs.getString("claimant_name"),
                rs.getObject("incident_date", LocalDate.class),
                rs.getLong("claimed_amount_cents"),
                rs.getString("description"),
                instant(rs, "received_at"),
                rs.getString("decision_outcome"),
                rs.getString("reason_code"),
                ruleTrace(rs.getString("rule_trace")),
                nullableLong(rs, "payable_amount_cents"),
                instant(rs, "decided_at"),
                rs.getObject("payment_id", UUID.class),
                rs.getString("payment_status"),
                rs.getString("ledger_ref"),
                instant(rs, "paid_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private List<String> ruleTrace(String value) {
        if (value == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(value, new TypeReference<List<String>>() {});
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not deserialize claim decision ruleTrace", exception);
        }
    }
}
