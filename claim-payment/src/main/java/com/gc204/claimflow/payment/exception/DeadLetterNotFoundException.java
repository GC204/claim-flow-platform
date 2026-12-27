package com.gc204.claimflow.payment.exception;

import java.util.UUID;

public class DeadLetterNotFoundException extends RuntimeException {
    public DeadLetterNotFoundException(UUID id) {
        super("Dead letter not found: " + id);
    }
}
