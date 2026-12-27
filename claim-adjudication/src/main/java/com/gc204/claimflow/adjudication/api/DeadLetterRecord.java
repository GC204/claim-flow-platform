package com.gc204.claimflow.adjudication.api;

import java.time.Instant;
import java.util.UUID;

public record DeadLetterRecord(
        UUID id,
        String originalTopic,
        UUID eventId,
        String payload,
        String errorClass,
        String failureType,
        int attempts,
        Instant createdAt,
        Instant replayedAt) {
}
