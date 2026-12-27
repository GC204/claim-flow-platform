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

    public void process(String message) {
        ApprovedPayment approval = parseAndValidate(message);
        PaymentRecord payment = reservationService.reserve(approval);
        resume(payment, approval.eventId());
    }

    public boolean resume(UUID paymentId, UUID eventId) {
        return resume(reservationService.findById(paymentId), eventId);
    }

    public boolean resume(PaymentRecord payment, UUID eventId) {
        PaymentRecord current = reservationService.findById(payment.id());
        if ("COMPLETED".equals(current.status())) {
            completionService.acknowledgeCompleted(current, eventId);
            return false;
        }

        LedgerEntry ledgerEntry = ledgerPort.post(current);
        demoFault.afterLedgerCommit();
        if (completionService.complete(current, ledgerEntry, eventId)) {
            return true;
        }

        PaymentRecord completed = reservationService.findById(current.id());
        if (!"COMPLETED".equals(completed.status())) {
            throw new IllegalStateException("Payment completion did not update a PENDING payment");
        }
        completionService.acknowledgeCompleted(completed, eventId);
        return false;
    }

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

    private UUID uuid(JsonNode node, String field) {
        try {
            return UUID.fromString(text(node, field));
        } catch (IllegalArgumentException exception) {
            throw new PoisonMessageException(field + " must be a UUID", exception);
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new PoisonMessageException(field + " is required");
        }
        return value.asText();
    }
}
