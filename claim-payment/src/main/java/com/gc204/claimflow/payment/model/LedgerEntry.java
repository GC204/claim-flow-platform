package com.gc204.claimflow.payment.model;

import java.time.Instant;
import java.util.UUID;

public record LedgerEntry(
        UUID id,
        String reference,
        UUID paymentId,
        long amountCents,
        Instant postedAt) {
}
