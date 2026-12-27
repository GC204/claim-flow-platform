package com.gc204.claimflow.intake.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record ClaimListItem(
        UUID claimId,
        String policyNumber,
        String claimantName,
        LocalDate incidentDate,
        long claimedAmountCents,
        String description,
        Instant receivedAt,
        String decisionOutcome,
        String reasonCode,
        List<String> ruleTrace,
        Long payableAmountCents,
        Instant decidedAt,
        UUID paymentId,
        String paymentStatus,
        String ledgerRef,
        Instant paidAt) {}
