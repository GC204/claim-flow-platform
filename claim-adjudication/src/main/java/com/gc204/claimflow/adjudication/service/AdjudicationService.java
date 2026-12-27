package com.gc204.claimflow.adjudication.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.gc204.claimflow.adjudication.exception.PoisonMessageException;
import com.gc204.claimflow.adjudication.model.ClaimReceivedProcessor;

@Service
public class AdjudicationService implements ClaimReceivedProcessor {
    private static final String CONSUMER_NAME = "claim-adjudication";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AdjudicationService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public void process(String message) {
        JsonNode envelope = parseAndValidate(message);
        UUID eventId = UUID.fromString(envelope.get("eventId").asText());
        UUID claimId = UUID.fromString(envelope.get("claimId").asText());
        JsonNode payload = envelope.get("payload");
        String policyNumber = payload.get("policyNumber").asText();
        LocalDate incidentDate = LocalDate.parse(payload.get("incidentDate").asText());
        long claimedAmountCents = payload.get("claimedAmountCents").asLong();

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

        Evaluation evaluation = evaluate(policyNumber, incidentDate, claimedAmountCents);
        UUID decisionId = UUID.randomUUID();
        Instant now = Instant.now();
        String ruleTrace = writeJson(evaluation.ruleTrace());
        int decisionInserted = jdbcTemplate.update(
                """
                INSERT INTO decisions (
                    id, claim_id, source_event_id, outcome, reason_code,
                    payable_amount_cents, rule_trace, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                ON CONFLICT (claim_id) DO NOTHING
                """,
                decisionId,
                claimId,
                eventId,
                evaluation.approved() ? "APPROVED" : "DENIED",
                evaluation.reasonCode(),
                evaluation.payableAmountCents(),
                ruleTrace,
                Timestamp.from(now));
        if (decisionInserted == 0) {
            return;
        }

        String eventType = evaluation.approved() ? "claim.approved" : "claim.denied";
        Map<String, Object> outputPayload = new LinkedHashMap<>();
        outputPayload.put("decisionId", decisionId.toString());
        if (evaluation.approved()) {
            outputPayload.put("payableAmountCents", evaluation.payableAmountCents());
        } else {
            outputPayload.put("reasonCode", evaluation.reasonCode());
        }
        outputPayload.put("ruleTrace", evaluation.ruleTrace());
        Map<String, Object> outputEnvelope = new LinkedHashMap<>();
        outputEnvelope.put("eventId", UUID.randomUUID().toString());
        outputEnvelope.put("eventType", eventType);
        outputEnvelope.put("eventVersion", 1);
        outputEnvelope.put("occurredAt", now.toString());
        outputEnvelope.put("claimId", claimId.toString());
        outputEnvelope.put("correlationId", envelope.get("correlationId").asText());
        outputEnvelope.put("payload", outputPayload);
        jdbcTemplate.update(
                """
                INSERT INTO outbox (id, event_id, aggregate_id, event_type, payload, created_at)
                VALUES (?, ?, ?, ?, ?::jsonb, ?)
                """,
                UUID.randomUUID(),
                UUID.fromString((String) outputEnvelope.get("eventId")),
                claimId,
                eventType,
                writeJson(outputEnvelope),
                Timestamp.from(now));
    }

    private JsonNode parseAndValidate(String message) {
        final JsonNode envelope;
        try {
            envelope = objectMapper.readTree(message);
        } catch (JsonProcessingException exception) {
            throw new PoisonMessageException("Message is not valid JSON", exception);
        }
        if (envelope == null || !envelope.isObject()) {
            throw new PoisonMessageException("Event envelope must be a JSON object");
        }
        requireText(envelope, "eventId");
        requireText(envelope, "eventType");
        requireText(envelope, "claimId");
        requireText(envelope, "correlationId");
        String occurredAt = requireText(envelope, "occurredAt");
        try {
            UUID.fromString(envelope.get("eventId").asText());
            UUID.fromString(envelope.get("claimId").asText());
            Instant.parse(occurredAt);
        } catch (RuntimeException exception) {
            throw new PoisonMessageException("Envelope identifiers or occurredAt are invalid", exception);
        }
        if (!"claim.received".equals(envelope.get("eventType").asText())) {
            throw new PoisonMessageException("eventType must be claim.received");
        }
        JsonNode version = envelope.get("eventVersion");
        if (version == null || !version.isIntegralNumber() || version.asInt() != 1) {
            throw new PoisonMessageException("eventVersion must be 1");
        }
        JsonNode payload = envelope.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new PoisonMessageException("payload must be a JSON object");
        }
        requireText(payload, "policyNumber");
        requireText(payload, "claimantName");
        requireText(payload, "description");
        String incidentDate = requireText(payload, "incidentDate");
        try {
            LocalDate.parse(incidentDate);
        } catch (RuntimeException exception) {
            throw new PoisonMessageException("incidentDate must be an ISO local date", exception);
        }
        JsonNode amount = payload.get("claimedAmountCents");
        if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong()
                || amount.asLong() <= 0) {
            throw new PoisonMessageException("claimedAmountCents must be a positive integer");
        }
        return envelope;
    }

    private String requireText(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new PoisonMessageException(field + " is required");
        }
        return value.asText();
    }

    private Evaluation evaluate(String policyNumber, LocalDate incidentDate, long claimedAmountCents) {
        List<String> trace = new ArrayList<>();
        Policy policy;
        try {
            policy = jdbcTemplate.queryForObject(
                    """
                    SELECT term_start, term_end, status, coverage_limit_cents, deductible_cents
                    FROM policy_catalog WHERE policy_number = ?
                    """,
                    (rs, rowNum) -> new Policy(
                            rs.getObject("term_start", LocalDate.class),
                            rs.getObject("term_end", LocalDate.class),
                            rs.getString("status"),
                            rs.getLong("coverage_limit_cents"),
                            rs.getLong("deductible_cents")),
                    policyNumber);
        } catch (EmptyResultDataAccessException exception) {
            trace.add("POLICY_EXISTS");
            return Evaluation.denied("POLICY_NOT_FOUND", trace);
        }

        trace.add("POLICY_EXISTS");
        if (!"ACTIVE".equals(policy.status())
                || incidentDate.isBefore(policy.termStart())
                || incidentDate.isAfter(policy.termEnd())) {
            trace.add("POLICY_ACTIVE");
            return Evaluation.denied("POLICY_LAPSED", trace);
        }
        trace.add("POLICY_ACTIVE");
        if (claimedAmountCents > policy.coverageLimitCents()) {
            trace.add("WITHIN_COVERAGE");
            return Evaluation.denied("OVER_LIMIT", trace);
        }
        trace.add("WITHIN_COVERAGE");
        long payableAmountCents = claimedAmountCents - policy.deductibleCents();
        if (payableAmountCents <= 0) {
            trace.add("ABOVE_DEDUCTIBLE");
            return Evaluation.denied("BELOW_DEDUCTIBLE", trace);
        }
        trace.add("ABOVE_DEDUCTIBLE");
        return Evaluation.approved(payableAmountCents, trace);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize adjudication event", exception);
        }
    }

    private record Policy(
            LocalDate termStart,
            LocalDate termEnd,
            String status,
            long coverageLimitCents,
            long deductibleCents) {
    }

    private record Evaluation(
            boolean approved,
            String reasonCode,
            Long payableAmountCents,
            List<String> ruleTrace) {

        static Evaluation denied(String reasonCode, List<String> trace) {
            return new Evaluation(false, reasonCode, null, List.copyOf(trace));
        }

        static Evaluation approved(long amount, List<String> trace) {
            return new Evaluation(true, null, amount, List.copyOf(trace));
        }
    }
}
