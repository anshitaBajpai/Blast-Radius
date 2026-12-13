package com.demo.payment.messaging;

import java.math.BigDecimal;
import java.time.Instant;

/** Payload published on payment.completed. amount is in major units. */
public record PaymentCompletedEvent(
        String paymentId,
        String orderId,
        BigDecimal amount,
        String currency,
        String status,
        Instant completedAt) {
}
