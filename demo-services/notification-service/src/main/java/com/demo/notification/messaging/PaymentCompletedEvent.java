package com.demo.notification.messaging;

import java.math.BigDecimal;

public record PaymentCompletedEvent(String orderId, BigDecimal amount, String currency, String status) {
}
