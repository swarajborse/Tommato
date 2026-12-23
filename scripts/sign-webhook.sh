#!/usr/bin/env bash
set -euo pipefail

# Generates X-Signature header and optionally sends a signed raw payload to /api/payments/webhook.
# Usage:
#   PAYMENT_WEBHOOK_SECRET=your_secret ./scripts/sign-webhook.sh payload.json [http://localhost:8080/api/payments/webhook]

if [[ $# -lt 1 ]]; then
  echo "Usage: PAYMENT_WEBHOOK_SECRET=<secret> $0 <raw-payload-file> [webhook-url]" >&2
  exit 1
fi

PAYLOAD_FILE="$1"
WEBHOOK_URL="${2:-}"

if [[ ! -f "$PAYLOAD_FILE" ]]; then
  echo "Payload file not found: $PAYLOAD_FILE" >&2
  exit 1
fi

if [[ -z "${PAYMENT_WEBHOOK_SECRET:-}" ]]; then
  echo "PAYMENT_WEBHOOK_SECRET environment variable must be set" >&2
  exit 1
fi

TIMESTAMP="$(date +%s)"
SIG_HEX="$( { printf '%s.' "$TIMESTAMP"; cat "$PAYLOAD_FILE"; } | openssl dgst -sha256 -hmac "$PAYMENT_WEBHOOK_SECRET" -hex | awk '{print $NF}' )"
HEADER="t=${TIMESTAMP},v1=${SIG_HEX}"

echo "X-Signature: ${HEADER}"

if [[ -n "$WEBHOOK_URL" ]]; then
  curl -sS -X POST "$WEBHOOK_URL" \
    -H "Content-Type: application/json" \
    -H "X-Signature: ${HEADER}" \
    --data-binary "@${PAYLOAD_FILE}"
  echo
fi
