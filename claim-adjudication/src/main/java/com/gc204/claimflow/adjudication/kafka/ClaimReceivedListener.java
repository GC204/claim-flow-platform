package com.gc204.claimflow.adjudication.kafka;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import com.gc204.claimflow.adjudication.model.ClaimReceivedProcessor;

@Component
public class ClaimReceivedListener {
    private final ClaimReceivedProcessor processor;

    public ClaimReceivedListener(ClaimReceivedProcessor processor) {
        this.processor = processor;
    }

    @KafkaListener(
            topics = "claim.received",
            groupId = "${spring.application.name}-claim-received")
    public void receive(String message) {
        processor.process(message);
    }
}
