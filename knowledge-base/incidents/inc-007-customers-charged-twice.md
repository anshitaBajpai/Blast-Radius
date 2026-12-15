---
title: Customers charged twice for one purchase
services: [payment-service, order-service]
date: 2026-07-22
severity: SEV1
---
## Impact
61 customers paid two times for the same purchase.

## Root cause
Checkout was slow, so customers pressed the button again. Each press created a new order with its own charge.
payment-service also has no idempotency key, so even a repeated request with the same order id takes a second payment.

## Resolution
The duplicates were found by customer, product and time, and refunded.

## Follow-up
Have the client send an idempotency key when placing an order, and have payment-service return the existing payment
when an order id was already charged.
