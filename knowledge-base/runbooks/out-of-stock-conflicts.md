---
title: Customers get HTTP 409 when ordering
services: [order-service, inventory-service]
---
## Symptoms
`POST /api/orders` returns 409 Conflict for one product while other products can still be ordered.

## Diagnose
Ask inventory-service for the level with `GET /api/inventory/{sku}`. A 409 means `available` is lower than the
quantity ordered, which is correct behaviour when the product has sold out.

## Fix
If the number is right, nothing is broken: restock or hide the product. If the warehouse count is higher, the stock
figure is wrong. Stock is held in memory, so a restart of inventory-service returns it to the starting values.
