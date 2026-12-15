---
title: Placing an order returns HTTP 500 because a downstream call failed
services: [order-service, payment-service, inventory-service]
---
## Symptoms
`POST /api/orders` returns 500. The order-service log shows `ResourceAccessException`, `HttpServerErrorException`
or `HttpClientErrorException`.

## Diagnose
The exception names the URL that failed:
- `/api/inventory/...` with connection refused: inventory-service is down or `INVENTORY_SERVICE_URL` is wrong.
- `/api/inventory/...` with 404: the SKU does not exist. order-service turns that 404 into a 500.
- `/api/payments/charge` with connection refused: payment-service is down or `PAYMENT_SERVICE_URL` is wrong.
- `/api/payments/charge` with 400: the amount was missing, zero or negative.

Then check the health of that service at `/actuator/health`.

## Fix
Restart the failed service or correct its URL and restart order-service. After a payment failure, look for orders
left in `PENDING_PAYMENT`: their stock was already reserved and the confirmation email was already sent.
