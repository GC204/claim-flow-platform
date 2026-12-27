package com.gc204.claimflow.intake.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record ClaimResponse(
        UUID id,
        String policyNumber,
        String claimantName,
        LocalDate incidentDate,
        long claimedAmountCents,
        String description,
        Instant createdAt) {
}
