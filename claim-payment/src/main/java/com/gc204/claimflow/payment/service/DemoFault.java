package com.gc204.claimflow.payment.service;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.gc204.claimflow.payment.exception.TransientProcessingException;

@Component
public class DemoFault {
    private final boolean enabled;
    private final AtomicBoolean armed;
    private final AtomicInteger failuresTriggered = new AtomicInteger();

    public DemoFault(@Value("${claimflow.payment.demo-fault.enabled:false}") boolean enabled) {
        this.enabled = enabled;
        this.armed = new AtomicBoolean(enabled);
    }

    public void afterLedgerCommit() {
        if (armed.compareAndSet(true, false)) {
            failuresTriggered.incrementAndGet();
            throw new TransientProcessingException("One-shot payment demo fault after ledger commit");
        }
    }

    public void arm() {
        if (!enabled) {
            throw new IllegalStateException("Payment demo fault is disabled");
        }
        armed.set(true);
    }

    public void disarm() {
        armed.set(false);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isArmed() {
        return armed.get();
    }

    public int failuresTriggered() {
        return failuresTriggered.get();
    }
}
