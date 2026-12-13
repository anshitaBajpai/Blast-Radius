package com.demo.payment.api;

public record ChargeResponse(String paymentId, String orderId, String status) {
}
