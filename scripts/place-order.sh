#!/usr/bin/env bash
# Places a demo order and shows its status before and after Kafka events flow.
# Usage: scripts/place-order.sh [SKU] [AMOUNT]
#   scripts/place-order.sh                 -> SKU-001, 49.99 (should end PAID)
#   scripts/place-order.sh SKU-001 20000   -> declined by payment-service (PAYMENT_FAILED)
#   scripts/place-order.sh SKU-003         -> out of stock (HTTP 409)
set -euo pipefail

ORDER_URL=${ORDER_URL:-http://localhost:8081}
SKU=${1:-SKU-001}
AMOUNT=${2:-49.99}

echo "Placing order: sku=$SKU amount=$AMOUNT"
RESPONSE=$(curl -sS -X POST "$ORDER_URL/api/orders" \
  -H 'Content-Type: application/json' \
  -d "{\"customerId\":\"cust-42\",\"sku\":\"$SKU\",\"quantity\":1,\"amount\":$AMOUNT,\"currency\":\"USD\"}")
echo "Response: $RESPONSE"

ORDER_ID=$(echo "$RESPONSE" | sed -n 's/.*"id":"\([^"]*\)".*/\1/p')
if [ -z "$ORDER_ID" ]; then
  echo "No order was created."
  exit 1
fi

sleep 2
echo "After events: $(curl -sS "$ORDER_URL/api/orders/$ORDER_ID")"
