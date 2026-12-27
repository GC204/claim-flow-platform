package com.gc204.claimflow.payment.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.gc204.claimflow.payment.api.PaymentRecoveryResult;
import com.gc204.claimflow.payment.model.PaymentRecord;
import com.gc204.claimflow.payment.repository.PaymentRepository;

@Service
public class PaymentRecoveryService {
    private final PaymentRepository paymentRepository;
    private final PaymentWorkflowService workflowService;
    private final Duration staleAfter;

    public PaymentRecoveryService(
            PaymentRepository paymentRepository,
            PaymentWorkflowService workflowService,
            @Value("${claimflow.payment.stale-after:PT5M}") Duration staleAfter) {
        this.paymentRepository = paymentRepository;
        this.workflowService = workflowService;
        this.staleAfter = staleAfter;
    }

    public PaymentRecoveryResult recoverStale() {
        List<PaymentRecord> stalePayments =
                paymentRepository.findStalePending(Instant.now().minus(staleAfter));
        int completed = 0;
        for (PaymentRecord payment : stalePayments) {
            if (workflowService.resume(payment, payment.sourceEventId())) {
                completed++;
            }
        }
        return new PaymentRecoveryResult(stalePayments.size(), completed);
    }
}
