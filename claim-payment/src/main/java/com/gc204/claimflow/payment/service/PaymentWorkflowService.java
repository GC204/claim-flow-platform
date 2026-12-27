package com.gc204.claimflow.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import com.gc204.claimflow.payment.exception.PoisonMessageException;
import com.gc204.claimflow.payment.model.ApprovedPayment;
import com.gc204.claimflow.payment.model.LedgerEntry;
import com.gc204.claimflow.payment.model.LedgerPort;
import com.gc204.claimflow.payment.model.PaymentRecord;

/**
 * Payment workflow service.
 * <p>
 * Orchestrates the end-to-end payment flow for an approved claim:
 * <ol>
 *   <li>Parse and validate a {@code claim.approved} event from the adjudication service.</li>
 *   <li>Reserve (create a PENDING) payment record.</li>
 *   <li>Post the amount to the synthetic ledger.</li>
 *   <li>Mark the payment as COMPLETED once the ledger commit succeeds.</li>
 * </ol>
 * The service supports resumable processing so a failed ledger commit or
 * completion can be retried safely without double-charging.
 * </p>
 */
@Service
public class PaymentWorkflowService {
    private final ObjectMapper objectMapper;
    private final PaymentReservationService reservationService;
    private final LedgerPort ledgerPort;
    private final PaymentCompletionService completionService;
    private final DemoFault demoFault;

    public PaymentWorkflowService(
            ObjectMapper objectMapper,
            PaymentReservationService reservationService,
            LedgerPort ledgerPort,
            PaymentCompletionService completionService,
            DemoFault demoFault) {
        this.objectMapper = objectMapper;
        this.reservationService = reservationService;
        this.ledgerPort = ledgerPort;
        this.completionService = completionService;
        this.demoFault = demoFault;
    }

    /**
     * Process a {@code claim.approved} event end to end.
     * <p>
     * Parses the approval message, reserves a payment record, then resumes
     * the workflow which posts to the ledger and marks the payment complete.
     * </p>
     *
     * @param message raw JSON {@code claim.approved} event envelope
     */
    public void process(String message) {
        ApprovedPayment approval = parseAndValidate(message);
        PaymentRecord payment = reservationService.reserve(approval);
        resume(payment, approval.eventId());
    }

    /**
     * Resume payment processing by payment id and event id.
     *
     * @param paymentId the payment record identifier
     * @param eventId   the originating event identifier
     * @return {@code true} if the payment was newly completed, {@code false} if it was already done
     */
    public boolean resume(UUID paymentId, UUID eventId) {
        return resume(reservationService.findById(paymentId), eventId);
    }

    /**
     * Resume payment processing for a given payment record.
     * <p>
     * If the payment is already COMPLETED, acknowledges completion and returns
     * {@code false} without re-posting to the ledger, making this method safe
     * to retry after a partial failure.
     * </p>
     *
     * @param payment the payment record to process
     * @param eventId the originating event identifier
     * @return {@code true} if the payment was newly completed, {@code false} if already done
     */
    public boolean resume(PaymentRecord payment, UUID eventId) {
        PaymentRecord current = reservationService.findById(payment.id());
        if ("COMPLETED".equals(current.status())) {
            // Already completed -- acknowledge and skip ledger posting to avoid double-charge.
            completionService.acknowledgeCompleted(current, eventId);
            return false;
        }

        // Post the reserved amount to the synthetic ledger.
        LedgerEntry ledgerEntry = ledgerPort.post(current);
        // Injection point for testing transient faults after ledger commit.
        demoFault.afterLedgerCommit();
        if (completionService.complete(current, ledgerEntry, eventId)) {
            return true;
        }

        // Confirm the completion actually persisted; if not, something went wrong.
        PaymentRecord completed = reservationService.findById(current.id());
        if (!"COMPLETED".equals(completed.status())) {
            throw new IllegalStateException("Payment completion did not update a PENDING payment");
        }
        completionService.acknowledgeCompleted(completed, eventId);
        return false;
    }

    /**
     * Parse and validate a {@code claim.approved} approval message.
     * <p>
     * Validates the event envelope (event id, claim id, correlation id,
     * occurred at, event type, event version) and the payload
     * (decision id, payable amount, rule trace). Any invalid message is
     * treated as a poison message.
     * </p>
     *
     * @param message raw JSON approval event envelope
     * @return the parsed and validated {@link ApprovedPayment}
     * @throws PoisonMessageException if the message is invalid JSON or fails schema validation
     */
    private ApprovedPayment parseAndValidate(String message) {
        final JsonNode envelope;
        try {
            envelope = objectMapper.readTree(message);
        } catch (JsonProcessingException exception) {
            throw new PoisonMessageException("Approval message is not valid JSON", exception);
        }
        if (envelope == null || !envelope.isObject()) {
            throw new PoisonMessageException("Approval envelope must be a JSON object");
        }

        UUID eventId = uuid(envelope, "eventId");
        UUID claimId = uuid(envelope, "claimId");
        text(envelope, "correlationId");
        try {
            Instant.parse(text(envelope, "occurredAt"));
        } catch (RuntimeException exception) {
            throw new PoisonMessageException("occurredAt must be an ISO instant", exception);
        }
        if (!"claim.approved".equals(text(envelope, "eventType"))) {
            throw new PoisonMessageException("eventType must be claim.approved");
        }
        JsonNode version = envelope.get("eventVersion");
        if (version == null || !version.isIntegralNumber() || version.asInt() != 1) {
            throw new PoisonMessageException("eventVersion must be 1");
        }

        JsonNode payload = envelope.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new PoisonMessageException("payload must be a JSON object");
        }
        uuid(payload, "decisionId");
        JsonNode amount = payload.get("payableAmountCents");
        if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong() || amount.asLong() <= 0) {
            throw new PoisonMessageException("payableAmountCents must be a positive integer");
        }
        JsonNode trace = payload.get("ruleTrace");
        if (trace == null || !trace.isArray()) {
            throw new PoisonMessageException("ruleTrace must be an array");
        }
        return new ApprovedPayment(eventId, claimId, envelope.get("correlationId").asText(), amount.asLong());
    }

    /**
     * Parse a textual UUID field from a JSON node.
     *
     * @param node the JSON node to read from
     * @param field the field name
     * @return the parsed UUID
     * @throws PoisonMessageException if the field is missing or not a valid UUID
     */
    private UUID uuid(JsonNode node, String field) {
        try {
            return UUID.fromString(text(node, field));
        } catch (IllegalArgumentException exception) {
            throw new PoisonMessageException(field + " must be a UUID", exception);
        }
    }

    /**
     * Require that a JSON node contains a non-blank textual value for a field.
     *
     * @param node the JSON node to read from
     * @param field the field name to require
     * @return the textual value of the field
     * @throws PoisonMessageException if the field is missing, non-textual, or blank
     */
    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new PoisonMessageException(field + " is required");
        }
        return value.asText();
    }
}
