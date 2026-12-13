package com.demo.notification.messaging;

import java.math.BigDecimal;

public record OrderCreatedEvent(String orderId, String customerId, BigDecimal amount, String currency) {
}
