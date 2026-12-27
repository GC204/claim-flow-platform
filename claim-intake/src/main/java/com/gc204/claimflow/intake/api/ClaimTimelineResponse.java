package com.gc204.claimflow.intake.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ClaimTimelineResponse(
        ClaimListItem claim,
        Instant receivedAt,
        Decision decision,
        Payment payment) {

    public record Decision(
            String outcome,
            String reasonCode,
            List<String> ruleTrace,
            Long payableAmountCents,
            Instant decidedAt) {}

    public record Payment(
            UUID paymentId,
            String status,
            String ledgerRef,
            Long amountCents,
            Instant paidAt) {}
}
