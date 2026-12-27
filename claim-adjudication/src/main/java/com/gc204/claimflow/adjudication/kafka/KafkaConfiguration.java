package com.gc204.claimflow.adjudication.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import com.gc204.claimflow.adjudication.exception.PoisonMessageException;

@Configuration
public class KafkaConfiguration {
    @Bean
    NewTopic claimApprovedTopic() {
        return TopicBuilder.name("claim.approved").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic claimDeniedTopic() {
        return TopicBuilder.name("claim.denied").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic claimReceivedDltTopic() {
        return TopicBuilder.name("claim.received.dlt").partitions(1).replicas(1).build();
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            DefaultErrorHandler errorHandler) {
        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(errorHandler);
        return factory;
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(DeadLetterRecoverer recoverer) {
        DefaultErrorHandler errorHandler =
                new DefaultErrorHandler(recoverer, new FixedBackOff(250L, 4L));
        errorHandler.addNotRetryableExceptions(PoisonMessageException.class);
        return errorHandler;
    }
}
