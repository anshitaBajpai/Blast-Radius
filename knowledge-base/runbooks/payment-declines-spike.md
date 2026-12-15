---
title: Sudden rise in declined payments
services: [payment-service, order-service]
---
## Symptoms
Many more orders than usual end in `PAYMENT_FAILED`. payment-service is healthy and returns HTTP 200,
with status `FAILED` in the body.

## Likely causes
- payment-service declines any amount above 10000 as suspected fraud. Amounts sent in the wrong unit
  (cents instead of dollars) cross that limit easily.
- The declines are not real: payment-service reports success, but order-service does not recognise the status value.

## Diagnose
Take one failed order and compare `GET /api/orders/{orderId}` with `GET /api/payments/{paymentId}`.
- Both say failed: compare the two amounts with what the customer saw at checkout.
- The payment succeeded but the order says failed: the status value changed between the services.

## Fix
Roll back whichever service changed the amount or the status value. Orders wrongly marked as failed were charged,
so correct their status and do not ask customers to pay again.
