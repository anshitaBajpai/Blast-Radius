package com.demo.inventory.api;

import com.demo.inventory.service.InventoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @GetMapping("/{sku}")
    public StockLevel getStock(@PathVariable String sku) {
        return inventoryService.getStock(sku);
    }

    /** Exposed but not called by any other service: changing it should be low risk. */
    @PostMapping("/reserve")
    public ReservationResult reserve(@RequestBody ReserveRequest request) {
        return inventoryService.reserve(request.orderId(), request.sku(), request.quantity());
    }
}
