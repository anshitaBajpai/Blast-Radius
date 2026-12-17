#!/usr/bin/env bash
# Asks the analyzer to review a pull request, the way GitHub's webhook does. Needs no public address.
# Usage: scripts/send-pull-request.sh OWNER/REPO NUMBER
# Set ANALYZER_GITHUB_WEBHOOK_SECRET and ANALYZER_GITHUB_TOKEN to the same values as for the analyzer.
set -euo pipefail

if [ $# -ne 2 ]; then
  echo "Usage: $0 OWNER/REPO NUMBER" >&2
  exit 2
fi
ANALYZER_URL=${ANALYZER_URL:-http://localhost:8080}
GITHUB_API_URL=${ANALYZER_GITHUB_API_URL:-https://api.github.com}
: "${ANALYZER_GITHUB_WEBHOOK_SECRET:?is not set}" "${ANALYZER_GITHUB_TOKEN:?is not set}"

# The token goes in through stdin, to keep it off the command line
PULL_REQUEST=$(printf 'header = "Authorization: Bearer %s"\n' "$ANALYZER_GITHUB_TOKEN" |
  curl -sS --fail --config - "$GITHUB_API_URL/repos/$1/pulls/$2")

BODY=$(mktemp)
trap 'rm -f "$BODY"' EXIT
printf '{"action":"synchronize","number":%d,"repository":{"full_name":"%s"},"pull_request":%s}' \
  "$2" "$1" "$PULL_REQUEST" > "$BODY"
SIGNATURE=$(openssl dgst -sha256 -hmac "$ANALYZER_GITHUB_WEBHOOK_SECRET" < "$BODY" | sed 's/^.* //')

curl -sS -X POST "$ANALYZER_URL/api/github/webhook" -H 'Content-Type: application/json' \
  -H 'X-GitHub-Event: pull_request' -H "X-Hub-Signature-256: sha256=$SIGNATURE" --data-binary "@$BODY"
echo
