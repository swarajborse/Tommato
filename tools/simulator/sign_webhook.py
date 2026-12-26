#!/usr/bin/env python3
"""Cross-platform raw-body HMAC-SHA256 signer for POST /api/payments/webhook.

Usage:
  PAYMENT_WEBHOOK_SECRET=<secret> python tools/simulator/sign_webhook.py payload.json [webhook_url]
"""

from __future__ import annotations

import hashlib
import hmac
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path


def sign_raw_body(secret: str, raw_body: bytes, timestamp: int | None = None) -> tuple[int, str]:
    ts = int(time.time()) if timestamp is None else timestamp
    signed_payload = f"{ts}.".encode("utf-8") + raw_body
    digest = hmac.new(secret.encode("utf-8"), signed_payload, hashlib.sha256).hexdigest()
    return ts, f"t={ts},v1={digest}"


def main() -> int:
    if len(sys.argv) < 2:
        print(
            "Usage: PAYMENT_WEBHOOK_SECRET=<secret> python tools/simulator/sign_webhook.py <payload-file> [webhook-url]",
            file=sys.stderr,
        )
        return 1

    secret = os.environ.get("PAYMENT_WEBHOOK_SECRET", "")
    if not secret:
        print("ERROR: PAYMENT_WEBHOOK_SECRET environment variable must be set", file=sys.stderr)
        return 1

    payload_path = Path(sys.argv[1])
    if not payload_path.is_file():
        print(f"ERROR: Payload file not found: {payload_path}", file=sys.stderr)
        return 1

    raw_body = payload_path.read_bytes()
    _, header_value = sign_raw_body(secret, raw_body)
    print(f"X-Signature: {header_value}")

    if len(sys.argv) >= 3:
        url = sys.argv[2]
        req = urllib.request.Request(
            url,
            data=raw_body,
            method="POST",
            headers={
                "Content-Type": "application/json",
                "X-Signature": header_value,
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=15) as resp:
                print(f"HTTP {resp.status}")
                print(resp.read().decode("utf-8", errors="replace"))
        except urllib.error.HTTPError as exc:
            body = exc.read().decode("utf-8", errors="replace")
            print(f"HTTP {exc.code}")
            print(body)
            return 2

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
