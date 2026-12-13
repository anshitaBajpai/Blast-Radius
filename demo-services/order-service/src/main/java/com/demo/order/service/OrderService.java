package com.demo.order.service;

import com.demo.order.api.CreateOrderRequest;
import com.demo.order.client.ChargeRequest;
import com.demo.order.client.ChargeResponse;
import com.demo.order.client.InventoryClient;
import com.demo.order.client.PaymentClient;
import com.demo.order.client.StockLevel;
import com.demo.order.domain.Order;
import com.demo.order.domain.OrderStatus;
import com.demo.order.domain.OrderStore;
import com.demo.order.messaging.OrderEventPublisher;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderStore store;
    private final InventoryClient inventoryClient;
    private final PaymentClient paymentClient;
    private final OrderEventPublisher eventPublisher;

    public OrderService(OrderStore store, InventoryClient inventoryClient,
                        PaymentClient paymentClient, OrderEventPublisher eventPublisher) {
        this.store = store;
        this.inventoryClient = inventoryClient;
        this.paymentClient = paymentClient;
        this.eventPublisher = eventPublisher;
    }

    public Order createOrder(CreateOrderRequest request) {
        // 1. REST call to inventory-service
        StockLevel stock = inventoryClient.getStock(request.sku());
        if (stock.available() < request.quantity()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Not enough stock for " + request.sku());
        }

        Order order = store.save(new Order(
                UUID.randomUUID().toString(), request.customerId(), request.sku(), request.quantity(),
                request.amount(), request.currency(), OrderStatus.PENDING_PAYMENT, null, Instant.now()));

        // 2. Kafka event: order.created
        eventPublisher.publishOrderCreated(order);

        // 3. REST call to payment-service; the final result arrives later on payment.completed
        ChargeResponse charge = paymentClient.charge(new ChargeRequest(order.id(), order.amount(), order.currency()));
        log.info("Requested payment {} for order {} (status {})", charge.paymentId(), order.id(), charge.status());

        return store.update(order.id(), o -> o.withPaymentId(charge.paymentId())).orElseThrow();
    }

    public Order getOrder(String orderId) {
        return store.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found: " + orderId));
    }
}
