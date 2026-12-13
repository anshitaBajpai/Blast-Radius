package com.demo.order.messaging;

import java.math.BigDecimal;
import java.time.Instant;

/** Payload published on order.created. amount is in major units (e.g. dollars). */
public record OrderCreatedEvent(
        String orderId,
        String customerId,
        String sku,
        int quantity,
        BigDecimal amount,
        String currency,
        Instant createdAt) {
}
