package com.gc204.claimflow.payment.model;

import java.time.Instant;
import java.util.UUID;

public record PaymentRecord(
        UUID id,
        UUID claimId,
        UUID sourceEventId,
        String correlationId,
        long amountCents,
        String status,
        String ledgerRef,
        Instant createdAt) {
}
