package com.demo.payment.service;

import com.demo.payment.api.ChargeRequest;
import com.demo.payment.api.ChargeResponse;
import com.demo.payment.domain.Payment;
import com.demo.payment.domain.PaymentStatus;
import com.demo.payment.messaging.PaymentEventPublisher;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentService {

    /** Simulated fraud rule: anything above this amount is declined. */
    private static final BigDecimal DECLINE_ABOVE = new BigDecimal("10000");

    private final Map<String, Payment> payments = new ConcurrentHashMap<>();
    private final PaymentEventPublisher eventPublisher;

    public PaymentService(PaymentEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    public ChargeResponse charge(ChargeRequest request) {
        if (request.amount() == null || request.amount().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        PaymentStatus status = request.amount().compareTo(DECLINE_ABOVE) > 0
                ? PaymentStatus.FAILED
                : PaymentStatus.SUCCEEDED;

        Payment payment = new Payment(UUID.randomUUID().toString(), request.orderId(), request.amount(),
                request.currency(), status, Instant.now());
        payments.put(payment.id(), payment);

        eventPublisher.publishPaymentCompleted(payment);
        return new ChargeResponse(payment.id(), payment.orderId(), status.name());
    }

    public Payment getPayment(String paymentId) {
        Payment payment = payments.get(paymentId);
        if (payment == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found: " + paymentId);
        }
        return payment;
    }
}
