package com.gc204.claimflow.intake.api;

public record ClaimSubmission(ClaimResponse claim, boolean created) {
}
