package com.demo.order.messaging;

import java.math.BigDecimal;
import java.time.Instant;

/** order-service's copy of the payment.completed payload. */
public record PaymentCompletedEvent(
        String paymentId,
        String orderId,
        BigDecimal amount,
        String currency,
        String status,
        Instant completedAt) {
}
