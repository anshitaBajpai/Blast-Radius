package com.demo.notification.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends customer emails (logged only). It prints amount as a currency value,
 * so it silently depends on amount being in major units (dollars, not cents).
 */
@Component
public class NotificationListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationListener.class);

    private final JsonMapper jsonMapper;

    public NotificationListener(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(topics = "order.created", groupId = "notification-service")
    public void onOrderCreated(String message) {
        OrderCreatedEvent event = jsonMapper.readValue(message, OrderCreatedEvent.class);
        log.info("EMAIL to {}: We received your order {} for {} {}",
                event.customerId(), event.orderId(), event.amount(), event.currency());
    }

    @KafkaListener(topics = "payment.completed", groupId = "notification-service")
    public void onPaymentCompleted(String message) {
        PaymentCompletedEvent event = jsonMapper.readValue(message, PaymentCompletedEvent.class);
        String outcome = "SUCCEEDED".equals(event.status()) ? "was successful" : "failed";
        log.info("EMAIL: Payment of {} {} for order {} {}",
                event.amount(), event.currency(), event.orderId(), outcome);
    }
}
