---
title: Kafka consumer group is falling behind
services: [order-service, inventory-service, notification-service]
---
## Symptoms
Everything that depends on events happens late: emails arrive long after the order, stock is reserved late,
and order status changes are delayed. REST endpoints respond normally.

## Diagnose
Describe the group and read the `LAG` column. The group ids match the service names.
```bash
# one group at a time
docker exec sia-kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group notification-service
```
- Lag growing on every partition: the consumer is too slow or stopped.
- Lag growing on one partition: one bad message or one very busy key is holding it up.
- No active members: the service is down or cannot reach the broker.

## Fix
Restart the service if it has no active members. If it is only slow, run more instances: each topic has
3 partitions, so more than 3 instances of one service brings no further gain.
Do not reset offsets to skip the backlog, because skipped `order.created` events mean stock is never reserved.
