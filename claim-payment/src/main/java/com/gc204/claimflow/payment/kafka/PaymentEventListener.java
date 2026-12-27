package com.gc204.claimflow.payment.kafka;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import com.gc204.claimflow.payment.service.PaymentWorkflowService;

@Component
public class PaymentEventListener {
    private final PaymentWorkflowService workflowService;

    public PaymentEventListener(PaymentWorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    @KafkaListener(
            topics = "claim.approved",
            groupId = "${spring.application.name}-approved")
    public void receive(String message) {
        workflowService.process(message);
    }
}
