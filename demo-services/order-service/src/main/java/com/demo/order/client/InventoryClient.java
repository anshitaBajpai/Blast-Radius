package com.demo.order.client;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/** Declarative REST client (Spring HTTP interface), the built-in alternative to Feign. */
@HttpExchange("/api/inventory")
public interface InventoryClient {

    @GetExchange("/{sku}")
    StockLevel getStock(@PathVariable String sku);
}
