---
title: Orders disappeared after order-service restarted
services: [order-service]
date: 2026-05-06
severity: SEV2
---
## Impact
Every order placed before the restart returned 404 Not Found. Customers could not see orders they had paid for.

## Root cause
order-service keeps orders only in memory, so a routine restart erased them. `payment.completed` events for those
orders were then read and ignored without a warning, because the order to update no longer existed.

## Resolution
Orders were rebuilt by replaying `order.created` and `payment.completed` from the beginning.

## Follow-up
Store orders in a database. Log a warning when an event refers to an unknown order.
