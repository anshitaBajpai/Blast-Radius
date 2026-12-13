package com.demo.order.client;

public record ChargeResponse(String paymentId, String orderId, String status) {
}
