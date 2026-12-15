---
title: A consumer cannot parse a Kafka message
services: [order-service, inventory-service, notification-service, payment-service]
---
## Symptoms
A listener logs the same Jackson exception about ten times for one offset and then moves on.
That single event is lost: one order gets no email, no stock reservation or no status change.

## Likely causes
The producer changed a field's type or sent something that is not JSON. Listeners read the message as a
string and parse it themselves, and there is no dead letter topic, so after the default retries the record is skipped.

## Diagnose
Read the message at the partition and offset from the error:
```bash
docker exec sia-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic order.created --partition 0 --offset 42 --max-messages 1
```
Compare its fields with the consumer's event record.

## Fix
Roll back the producer. Then publish a corrected copy of every skipped event, because consumers will not
return to them on their own.
