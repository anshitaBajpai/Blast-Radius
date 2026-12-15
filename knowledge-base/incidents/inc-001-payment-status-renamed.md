---
title: Paid orders shown as failed after a payment status was renamed
services: [payment-service, order-service, notification-service]
date: 2026-02-11
severity: SEV1
---
## Impact
For 47 minutes every successful payment was recorded as `PAYMENT_FAILED`, and customers received an email saying
their payment had failed although their card was charged.

## Root cause
A refactoring in payment-service renamed the status `SUCCEEDED` to `SUCCESS`. order-service and notification-service
compare the status in `payment.completed` with the text `SUCCEEDED` and treat everything else as a failure.
The field was still a string, so nothing failed to compile or parse.

## Resolution
payment-service was rolled back. Orders were corrected by comparing them with the payment records.

## Follow-up
Treat enum values that leave a service as part of its contract, and review renames for impact on consumers.
