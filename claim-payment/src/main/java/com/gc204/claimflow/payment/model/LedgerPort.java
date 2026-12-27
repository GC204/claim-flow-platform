package com.gc204.claimflow.payment.model;

public interface LedgerPort {
    LedgerEntry post(PaymentRecord payment);
}
