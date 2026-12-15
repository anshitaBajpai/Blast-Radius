---
title: Orders stay in PENDING_PAYMENT
services: [order-service, payment-service]
---
## Symptoms
Orders are created but `GET /api/orders/{orderId}` keeps returning `PENDING_PAYMENT`, minutes after checkout.
Customers have the "We received your order" email but never get the payment email.

## Likely causes
- order-service is not consuming `payment.completed`, so the final status never arrives.
- The charge call to payment-service failed. The order is saved and `order.created` is published before the
  charge, so a failed charge leaves the order behind in `PENDING_PAYMENT`.
- payment-service charged the card but could not publish `payment.completed`.

## Diagnose
1. Look in the order-service log for `Requested payment`. If that line is missing for the order, the charge call failed.
2. If the line is there, look for `is now PAID` or `is now PAYMENT_FAILED`. If neither appears, the event did not arrive.
3. Check the consumer group:
   ```bash
   docker exec sia-kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group order-service
   ```

## Fix
If the consumer is stopped or lagging, restart order-service and follow the consumer lag runbook.
If the charge call failed, confirm with `GET /api/payments/{paymentId}` that no payment exists before anyone
retries the order, because payment-service does not detect repeated charges.
