package com.gc204.claimflow.payment.model;

import java.util.UUID;

public record ApprovedPayment(
        UUID eventId,
        UUID claimId,
        String correlationId,
        long amountCents) {
}
