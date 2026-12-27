package com.gc204.claimflow.payment.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.gc204.claimflow.payment.service.PaymentRecoveryService;

@RestController
@RequestMapping("/ops/payments")
public class PaymentRecoveryController {
    private final PaymentRecoveryService recoveryService;

    public PaymentRecoveryController(PaymentRecoveryService recoveryService) {
        this.recoveryService = recoveryService;
    }

    @PostMapping("/recover-stale")
    public ResponseEntity<PaymentRecoveryResult> recoverStale() {
        return ResponseEntity.ok(recoveryService.recoverStale());
    }
}
