package com.demo.inventory.api;

public record ReservationResult(String orderId, String sku, boolean reserved, int remaining) {
}
