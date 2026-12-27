package com.gc204.claimflow.intake.exception;

public class ClaimConflictException extends RuntimeException {
    public ClaimConflictException() {
        super("The idempotency key has already been used with a different claim body");
    }
}
