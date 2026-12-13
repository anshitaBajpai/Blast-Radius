package com.demo.payment.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record Payment(
        String id,
        String orderId,
        BigDecimal amount,
        String currency,
        PaymentStatus status,
        Instant processedAt) {
}
