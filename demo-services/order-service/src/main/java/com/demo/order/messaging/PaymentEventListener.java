package com.demo.order.messaging;

import com.demo.order.domain.OrderStatus;
import com.demo.order.domain.OrderStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentEventListener {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventListener.class);

    private final OrderStore store;
    private final JsonMapper jsonMapper;

    public PaymentEventListener(OrderStore store, JsonMapper jsonMapper) {
        this.store = store;
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(topics = "payment.completed", groupId = "order-service")
    public void onPaymentCompleted(String message) {
        PaymentCompletedEvent event = jsonMapper.readValue(message, PaymentCompletedEvent.class);
        OrderStatus newStatus = "SUCCEEDED".equals(event.status()) ? OrderStatus.PAID : OrderStatus.PAYMENT_FAILED;
        store.update(event.orderId(), order -> order.withStatus(newStatus));
        log.info("Order {} is now {}", event.orderId(), newStatus);
    }
}
