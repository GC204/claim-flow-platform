package com.gc204.claimflow.intake;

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
}
