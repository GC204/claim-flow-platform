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

/**
 * Claim adjudication service.
 * <p>
 * Consumes {@code claim.received} events, validates the policy against the
 * incident, produces an approve/deny decision, and persists the outcome using
 * the transactional outbox pattern so that downstream services (intake, payment)
 * receive a reliable {@code claim.approved} or {@code claim.denied} event.
 * </p>
 *
 * <h3>Processing flow</h3>
 * <ol>
 *   <li>Parse and validate the incoming JSON event envelope.</li>
 *   <li>Insert into the {@code inbox} table with
 *       {@code ON CONFLICT DO NOTHING} for at-least-once idempotent processing.</li>
 *   <li>Evaluate coverage rules (policy active, within limit, above deductible).</li>
 *   <li>Insert a decision row into {@code decisions} keyed by claim id.</li>
 *   <li>Publish an outcome event to the {@code outbox} table for Kafka delivery.</li>
 * </ol>
 *
 * <h3>Idempotency</h3>
 * Processing a duplicate {@code claim.received} event for the same
 * {@code (consumer_name, event_id)} is a no-op because the inbox insert
 * conflicts and returns zero rows.
 */
@Service
public class AdjudicationService implements ClaimReceivedProcessor {
    private static final String CONSUMER_NAME = "claim-adjudication";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AdjudicationService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Process a {@code claim.received} event within a single transaction.
     * <p>
     * The method is idempotent: re-processing the same event id for this
     * consumer is a no-op thanks to the inbox unique constraint.
     * </p>
     *
     * @param message raw JSON event envelope as a string
     */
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

        // Record the event in the inbox for idempotent, at-least-once processing.
        // ON CONFLICT DO NOTHING makes duplicate event ids a safe no-op.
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
            // Event already processed for this consumer -- nothing to do.
            return;
        }

        // Evaluate coverage rules and produce an approve/deny decision with a rule trace.
        Evaluation evaluation = evaluate(policyNumber, incidentDate, claimedAmountCents);
        UUID decisionId = UUID.randomUUID();
        Instant now = Instant.now();
        String ruleTrace = writeJson(evaluation.ruleTrace());

        // Persist the decision keyed by claim id; ON CONFLICT DO NOTHING guards
        // against duplicate decisions for the same claim.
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
            // A decision for this claim already exists -- nothing to do.
            return;
        }

        // Build and publish the outcome event to the outbox table for Kafka delivery.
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

    /**
     * Parse and validate a {@code claim.received} event envelope.
     *
     * @param message raw JSON event envelope
     * @return the parsed {@link JsonNode} envelope
     * @throws PoisonMessageException if the message is invalid JSON or fails schema validation
     */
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

    /**
     * Require that a JSON node contains a non-blank textual value for a field.
     *
     * @param object the JSON object to read from
     * @param field  the field name to require
     * @return the textual value of the field
     * @throws PoisonMessageException if the field is missing, non-textual, or blank
     */
    private String requireText(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new PoisonMessageException(field + " is required");
        }
        return value.asText();
    }

    /**
     * Evaluate coverage rules against the policy catalog.
     *
     * @param policyNumber        the policy number to look up
     * @param incidentDate        the date of the incident
     * @param claimedAmountCents  the amount claimed in cents
     * @return an {@link Evaluation} describing approval/denial plus a rule trace
     */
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

    /**
     * Serialize a value to JSON using the configured ObjectMapper.
     *
     * @param value the object to serialize
     * @return JSON string representation
     * @throws IllegalStateException if serialization fails
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize adjudication event", exception);
        }
    }

    /**
     * Policy record loaded from the {@code policy_catalog} table.
     *
     * @param termStart          policy start date
     * @param termEnd            policy end date
     * @param status             policy status (e.g. ACTIVE)
     * @param coverageLimitCents maximum covered amount in cents
     * @param deductibleCents    deductible subtracted before payout in cents
     */
    private record Policy(
            LocalDate termStart,
            LocalDate termEnd,
            String status,
            long coverageLimitCents,
            long deductibleCents) {
    }

    /**
     * Adjudication evaluation result with a human-readable rule trace.
     *
     * @param approved            whether the claim was approved
     * @param reasonCode          denial reason code (null when approved)
     * @param payableAmountCents  amount payable in cents (null when denied)
     * @param ruleTrace           ordered list of rule check names applied
     */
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
