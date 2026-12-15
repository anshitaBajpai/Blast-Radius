---
title: Amounts sent in cents instead of dollars
services: [order-service, payment-service, notification-service]
date: 2026-03-04
severity: SEV1
---
## Impact
Customers were charged 100 times the price. Emails showed an order of 49.99 USD as 4999 USD, and orders over
100 dollars were declined by the fraud limit.

## Root cause
order-service started to send `amount` in minor units to prepare for a new currency library. The field name and type
did not change, and payment-service and notification-service still read it as major units.

## Resolution
order-service was rolled back and the overcharged payments were refunded.

## Follow-up
A change of unit needs a new field name, such as `amountMinor`, so old readers cannot misread it.
