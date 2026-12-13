package com.demo.inventory.messaging;

/** inventory-service only reads the fields it needs from order.created. */
public record OrderCreatedEvent(String orderId, String sku, int quantity) {
}
