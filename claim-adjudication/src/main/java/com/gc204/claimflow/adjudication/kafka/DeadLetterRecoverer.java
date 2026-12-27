package com.gc204.claimflow.adjudication.kafka;

import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.stereotype.Component;
import com.gc204.claimflow.adjudication.service.DeadLetterService;

@Component
public class DeadLetterRecoverer implements ConsumerRecordRecoverer {
    private final DeadLetterService deadLetterService;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public DeadLetterRecoverer(
            DeadLetterService deadLetterService,
            KafkaTemplate<String, String> kafkaTemplate) {
        this.deadLetterService = deadLetterService;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception failure) {
        boolean poison = DeadLetterService.isPoison(failure);
        String failureType = poison ? "POISON" : "TRANSIENT";
        int attempts = poison ? 1 : 5;
        deadLetterService.record(record, failure, failureType, attempts);

        try {
            kafkaTemplate.send(
                            record.topic() + ".dlt",
                            record.key() == null ? null : record.key().toString(),
                            deadLetterService.dltPayload(record, failure, failureType, attempts))
                    .get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing dead-letter event", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Could not publish dead-letter event", exception);
        }
    }
}
