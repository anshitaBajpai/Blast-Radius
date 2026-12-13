package com.demo.inventory.service;

import com.demo.inventory.api.ReservationResult;
import com.demo.inventory.api.StockLevel;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InventoryService {

    private final Map<String, Integer> stock = new ConcurrentHashMap<>(Map.of(
            "SKU-001", 100,
            "SKU-002", 5,
            "SKU-003", 0));

    public StockLevel getStock(String sku) {
        Integer available = stock.get(sku);
        if (available == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown SKU: " + sku);
        }
        return new StockLevel(sku, available);
    }

    public synchronized ReservationResult reserve(String orderId, String sku, int quantity) {
        int available = getStock(sku).available();
        if (available < quantity) {
            return new ReservationResult(orderId, sku, false, available);
        }
        stock.put(sku, available - quantity);
        return new ReservationResult(orderId, sku, true, available - quantity);
    }
}
