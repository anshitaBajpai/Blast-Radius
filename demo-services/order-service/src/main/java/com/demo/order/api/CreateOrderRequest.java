package com.demo.order.api;

import java.math.BigDecimal;

public record CreateOrderRequest(
        String customerId,
        String sku,
        int quantity,
        BigDecimal amount,
        String currency) {
}
