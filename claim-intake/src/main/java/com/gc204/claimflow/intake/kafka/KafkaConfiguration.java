package com.gc204.claimflow.intake.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaConfiguration {
    @Bean
    NewTopic claimReceivedTopic() {
        return TopicBuilder.name("claim.received").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic claimApprovedTopic() {
        return TopicBuilder.name("claim.approved").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic claimDeniedTopic() {
        return TopicBuilder.name("claim.denied").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic paymentCompletedTopic() {
        return TopicBuilder.name("payment.completed").partitions(1).replicas(1).build();
    }
}
