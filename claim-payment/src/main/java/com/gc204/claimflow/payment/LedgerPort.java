package com.gc204.claimflow.payment;

public interface LedgerPort {
    LedgerEntry post(PaymentRecord payment);
}
