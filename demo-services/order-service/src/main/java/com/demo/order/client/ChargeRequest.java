package com.demo.order.client;

import java.math.BigDecimal;

/** order-service's copy of payment-service's request body. */
public record ChargeRequest(String orderId, BigDecimal amount, String currency) {
}
