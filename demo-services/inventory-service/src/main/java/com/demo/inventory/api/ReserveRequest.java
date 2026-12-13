package com.demo.inventory.api;

public record ReserveRequest(String orderId, String sku, int quantity) {
}
