package com.gc204.claimflow.adjudication.service;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import com.gc204.claimflow.adjudication.api.DeadLetterRecord;

@Service
public class DeadLetterReplayService {
    private final DeadLetterService deadLetterService;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public DeadLetterReplayService(
            DeadLetterService deadLetterService,
            KafkaTemplate<String, String> kafkaTemplate) {
        this.deadLetterService = deadLetterService;
        this.kafkaTemplate = kafkaTemplate;
    }

    public void replay(UUID id) {
        DeadLetterRecord record = deadLetterService.find(id);
        String key = deadLetterService.partitionKey(id);
        try {
            kafkaTemplate.send(record.originalTopic(), key, record.payload()).get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while replaying dead-letter event", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Could not replay dead-letter event", exception);
        }
        deadLetterService.markReplayed(id);
    }
}
