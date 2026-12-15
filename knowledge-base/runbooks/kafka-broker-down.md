---
title: Kafka broker is unreachable
services: [order-service, inventory-service, notification-service, payment-service]
---
## Symptoms
All four services log `Connection to node -1 could not be established` or `Bootstrap broker disconnected`.
On an order-service that started during the outage, creating an order hangs for up to a minute and then fails,
because the producer waits for topic metadata. One that was already running keeps accepting and charging orders.

## Diagnose
Check that the container is running with `docker ps --filter name=sia-kafka` and read `docker logs sia-kafka`.
Confirm that `KAFKA_BOOTSTRAP_SERVERS` points at the right host and port in every service.

## Fix
Start the broker with `docker compose up -d kafka`. Consumers reconnect by themselves.
Producers drop events they could not deliver within two minutes. Orders from the outage may therefore have been
charged without any event being published, so check the payment before a customer places the order again.
