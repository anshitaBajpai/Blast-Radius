package com.demo.payment.api;

import java.math.BigDecimal;

/** amount is in major units (e.g. 49.99 means $49.99). */
public record ChargeRequest(String orderId, BigDecimal amount, String currency) {
}
