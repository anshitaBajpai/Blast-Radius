---
title: More units sold than were in stock
services: [inventory-service, order-service]
date: 2026-08-30
severity: SEV2
---
## Impact
During a promotion 18 customers paid for a product that had already sold out.

## Root cause
order-service checks the stock level over REST, but the reservation happens later, when inventory-service reads
`order.created`. Two orders at the same moment both pass the check. The second reservation is logged as `reserved=false`
and nothing acts on it, so the customer is still charged.

## Resolution
Affected orders were refunded.

## Follow-up
Reserve the stock with `POST /api/inventory/reserve` before charging, and cancel the order if that fails.
