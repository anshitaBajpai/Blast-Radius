package com.demo.order.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record Order(
        String id,
        String customerId,
        String sku,
        int quantity,
        BigDecimal amount,
        String currency,
        OrderStatus status,
        String paymentId,
        Instant createdAt) {

    public Order withStatus(OrderStatus newStatus) {
        return new Order(id, customerId, sku, quantity, amount, currency, newStatus, paymentId, createdAt);
    }

    public Order withPaymentId(String newPaymentId) {
        return new Order(id, customerId, sku, quantity, amount, currency, status, newPaymentId, createdAt);
    }
}
