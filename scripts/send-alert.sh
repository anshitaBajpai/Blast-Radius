#!/usr/bin/env bash
# Sends an alert the way Splunk's webhook does, waits for the investigation and prints the note.
# Usage: scripts/send-alert.sh [FILE]     default: scripts/sample-alert.json
set -euo pipefail

ANALYZER_URL=${ANALYZER_URL:-http://localhost:8080}
FILE=${1:-$(dirname "$0")/sample-alert.json}

RESPONSE=$(curl -sS --fail-with-body -X POST "$ANALYZER_URL/api/incidents/splunk" \
  -H 'Content-Type: application/json' --data-binary "@$FILE")
ID=$(echo "$RESPONSE" | sed -n 's/.*"id":"\([^"]*\)".*/\1/p')
echo "Incident $ID" >&2

for _ in $(seq 1 100); do
  # 202 means it is still running
  STATUS=$(curl -sS -o /dev/null -w '%{http_code}' "$ANALYZER_URL/api/incidents/$ID/note")
  if [ "$STATUS" != 202 ]; then
    curl -sS "$ANALYZER_URL/api/incidents/$ID/note"
    exit 0
  fi
  sleep 3
done
echo "Still running after 5 minutes. Try later: $ANALYZER_URL/api/incidents/$ID/note" >&2
exit 1
