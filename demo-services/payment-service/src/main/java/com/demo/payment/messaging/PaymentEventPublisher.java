package com.demo.payment.messaging;

import com.demo.payment.domain.Payment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentEventPublisher {

    /** Topic name held in a constant (another pattern the dependency scanner must handle). */
    public static final String TOPIC = "payment.completed";

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;

    public PaymentEventPublisher(KafkaTemplate<String, String> kafkaTemplate, JsonMapper jsonMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
    }

    public void publishPaymentCompleted(Payment payment) {
        PaymentCompletedEvent event = new PaymentCompletedEvent(payment.id(), payment.orderId(),
                payment.amount(), payment.currency(), payment.status().name(), payment.processedAt());
        kafkaTemplate.send(TOPIC, payment.orderId(), jsonMapper.writeValueAsString(event));
    }
}
