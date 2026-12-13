package com.demo.inventory.messaging;

import com.demo.inventory.api.ReservationResult;
import com.demo.inventory.service.InventoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class OrderCreatedListener {

    private static final Logger log = LoggerFactory.getLogger(OrderCreatedListener.class);

    private final InventoryService inventoryService;
    private final JsonMapper jsonMapper;

    public OrderCreatedListener(InventoryService inventoryService, JsonMapper jsonMapper) {
        this.inventoryService = inventoryService;
        this.jsonMapper = jsonMapper;
    }

    /** Topic name is a placeholder resolved from application.yml. */
    @KafkaListener(topics = "${app.kafka.topics.order-created}", groupId = "inventory-service")
    public void onOrderCreated(String message) {
        OrderCreatedEvent event = jsonMapper.readValue(message, OrderCreatedEvent.class);
        ReservationResult result = inventoryService.reserve(event.orderId(), event.sku(), event.quantity());
        log.info("Reservation for order {}: reserved={}, remaining={}", event.orderId(), result.reserved(), result.remaining());
    }
}
