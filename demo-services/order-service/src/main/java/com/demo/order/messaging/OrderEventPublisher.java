package com.demo.order.messaging;

import com.demo.order.domain.Order;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The topic name is not in this file: it comes from app.kafka.topics.order-created. */
@Component
public class OrderEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final String orderCreatedTopic;

    public OrderEventPublisher(KafkaTemplate<String, String> kafkaTemplate, JsonMapper jsonMapper,
                               @Value("${app.kafka.topics.order-created}") String orderCreatedTopic) {
        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
        this.orderCreatedTopic = orderCreatedTopic;
    }

    public void publishOrderCreated(Order order) {
        OrderCreatedEvent event = new OrderCreatedEvent(order.id(), order.customerId(), order.sku(),
                order.quantity(), order.amount(), order.currency(), order.createdAt());
        kafkaTemplate.send(orderCreatedTopic, order.id(), jsonMapper.writeValueAsString(event));
    }
}
