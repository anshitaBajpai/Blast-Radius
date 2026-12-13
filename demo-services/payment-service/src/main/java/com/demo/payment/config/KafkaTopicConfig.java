package com.demo.payment.config;

import com.demo.payment.messaging.PaymentEventPublisher;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    @Bean
    NewTopic paymentCompletedTopic() {
        return TopicBuilder.name(PaymentEventPublisher.TOPIC).partitions(3).replicas(1).build();
    }
}
