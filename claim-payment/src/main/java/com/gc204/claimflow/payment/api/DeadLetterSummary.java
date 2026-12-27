package com.gc204.claimflow.payment.api;

import java.util.List;

public record DeadLetterSummary(long unreplayedCount, List<DeadLetterRecord> deadLetters) {
}
