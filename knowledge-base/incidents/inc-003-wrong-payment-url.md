---
title: Checkout down after a deployment set the wrong payment URL
services: [order-service, payment-service]
date: 2026-03-27
severity: SEV1
---
## Impact
No order could be completed for 22 minutes. Customers saw an error page but still received the order confirmation email.

## Root cause
A deployment changed `PAYMENT_SERVICE_URL` to a host that does not exist. order-service starts without checking it,
so the health check stayed green and the first real charge failed with `ResourceAccessException`.

## Resolution
The variable was corrected and order-service restarted. Orders left in `PENDING_PAYMENT` were cancelled by hand
and their reserved stock was released.

## Follow-up
Check the downstream URLs during startup so a wrong value stops the deployment.
