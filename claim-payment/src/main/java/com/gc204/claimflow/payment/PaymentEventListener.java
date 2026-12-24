package com.gc204.claimflow.payment;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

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
