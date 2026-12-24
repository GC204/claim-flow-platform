package com.gc204.claimflow.payment;

import java.util.List;

public record DeadLetterSummary(long unreplayedCount, List<DeadLetterRecord> deadLetters) {
}
