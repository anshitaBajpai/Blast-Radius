---
title: Stock not reserved after the order topic was renamed in configuration
services: [order-service, inventory-service, notification-service]
date: 2026-04-15
severity: SEV2
---
## Impact
For three hours new orders reserved no stock and no order emails went out. Payments worked, so nobody noticed until
the warehouse reported the mismatch.

## Root cause
`app.kafka.topics.order-created` was changed to `orders.created.v2` in order-service only. Consumers stayed subscribed to
`order.created`, which went quiet. A consumer with nothing to read has no lag and logs no error.

## Resolution
The old topic name was restored and the missed events were copied from the new topic to the old one.

## Follow-up
Alert when a normally busy topic receives no messages.
