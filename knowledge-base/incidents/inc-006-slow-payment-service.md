---
title: Slow payment-service made all of order-service unresponsive
services: [payment-service, order-service]
date: 2026-06-18
severity: SEV1
---
## Impact
For 35 minutes every order-service request timed out, including simple order lookups that do not use payments.

## Root cause
payment-service answered in about 60 seconds instead of milliseconds. The REST client in order-service has no timeout,
so each checkout held a request thread until none were left for other requests.

## Resolution
payment-service was restarted, and order-service recovered once the waiting calls ended.

## Follow-up
Set connect and read timeouts on both REST clients in order-service and add a circuit breaker around the charge call.
