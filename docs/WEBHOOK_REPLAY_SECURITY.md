# Payment Webhook Replay & Security Report (`docs/WEBHOOK_REPLAY_SECURITY.md`)

**Audit Date:** 2026-12-26 (`main`, Phase 11)

---

## 1. Source Code Verification

| Control | Source Location | Exact Behavior |
|---|---|---|
| Raw request body bytes | `PaymentWebhookController.java` | Reads `@RequestBody(required = false) byte[] rawBody` directly — never re-serializes parsed JSON before HMAC verification. |
| Constant-time HMAC-SHA256 | `WebhookSignatureService.java` (`verifySignature`) | Parses `X-Signature: t=<unix_seconds>,v1=<64-hex>`, computes `HmacSHA256(PAYMENT_WEBHOOK_SECRET, "<t>." + rawBody)`, compares digests using `MessageDigest.isEqual`. |
| Timestamp freshness window | `WebhookSignatureService.java` (`validateTimestampFreshness`) | Rejects `now - t > tolerance` (`TIMESTAMP_EXPIRED`) and `t - now > tolerance` (`TIMESTAMP_FUTURE`) with HTTP `401` (`INVALID_WEBHOOK_SIGNATURE`) **before** JSON parsing or event-ID lookup. Default `PAYMENT_WEBHOOK_TOLERANCE_SECONDS=300`. |
| Durable event-ID deduplication | `PaymentWebhookService.java`, `WebhookProcessingTxService.java`, `V3__payment_management.sql` | Computes SHA-256 hex `payload_hash` over `rawBody`; unique constraint `uq_payment_webhook_events_provider_event_id` enforces exactly-once processing atomically inside `Propagation.REQUIRES_NEW`. |
| Single succeeded payment invariant | `V3__payment_management.sql` | Partial unique index `uq_payments_order_succeeded ON payments (order_id) WHERE status = 'SUCCEEDED'` prevents double payment even under distinct event IDs. |
| Audit logging without secret leaks | `WebhookAttemptAuditService.java` | Logs outcome metadata (`SIGNATURE_MISSING`, `SIGNATURE_MALFORMED`, `SIGNATURE_INVALID`, `TIMESTAMP_EXPIRED`, `TIMESTAMP_FUTURE`, `DUPLICATE_ACKNOWLEDGED`, `PAYLOAD_CONFLICT`, `PROCESSED`) without recording webhook secrets or full signatures. |

---

## 2. Legitimate Provider Retry (`200 duplicate:true`) vs Malicious Replay (`401` / `409`)

A common misconception is treating every duplicate webhook HTTP `200` as a replay vulnerability. Payment gateways (Stripe, Razorpay, etc.) use **at-least-once delivery** and retry identical signed events if a response times out.

| Scenario | HTTP Status | Error / Body | Side Effects | Why |
|---|---:|---|---|---|
| Missing / malformed / wrong HMAC signature | **`401`** | `INVALID_WEBHOOK_SIGNATURE` | None (payment unchanged, audited) | Blocks forged requests |
| Tampered raw body (even whitespace change) | **`401`** | `INVALID_WEBHOOK_SIGNATURE` | None | HMAC binds exact raw bytes |
| **Captured old event replayed after `> 300s`** (even if already processed!) | **`401`** | `INVALID_WEBHOOK_SIGNATURE` (`TIMESTAMP_EXPIRED`) | None | Freshness runs **before** idempotency check |
| Future timestamp `> +300s` | **`401`** | `INVALID_WEBHOOK_SIGNATURE` (`TIMESTAMP_FUTURE`) | None | Prevents pre-signed future-dated attacks |
| **Same `event_id` + same raw payload within `<= 300s`** (provider retry) | **`200`** | `acknowledged: true, duplicate: true, status: "PROCESSED"` | **None** (`paid_at` unchanged) | Safe idempotent ack so provider stops retrying |
| **Same `event_id` + modified payload within `<= 300s`** | **`409`** | `WEBHOOK_PAYLOAD_CONFLICT` | None (audited `PAYLOAD_CONFLICT`) | Blocks event-ID hijacking / mutation |
| **Different `event_id` targeting an already-paid order** | **`409`** | `PAYMENT_CONFLICT` | None (`uq_payments_order_succeeded`) | Prevents double settlement |
| Amount mismatch / missing `PENDING` payment | **`400` / `404`** | `INVALID_REQUEST` / `RESOURCE_NOT_FOUND` | Rolled back atomically | Prevents underpayment or unsolicited settlement |
| Concurrent identical deliveries racing simultaneously | One primary `200 duplicate:false`, rest `200 duplicate:true` | Backed by DB unique constraint | Exactly one `SUCCEEDED` update | Safe multi-worker / multi-instance concurrency |

---

## 3. Verified Test Evidence

- Unit: `WebhookSignatureServiceTest` (7), `PaymentServiceUnitTest` (4), `MockPaymentProviderTest` (1)
- Integration (PostgreSQL 16 Testcontainers):
  - `PaymentWebhookSecurityIT` — missing, malformed, wrong secret, tampered whitespace body, expired (`now - 301s`), future (`now + 305s`), wrong amount/currency, unknown order, missing payment, unsupported event type
  - `PaymentWebhookIdempotencyAndConcurrencyIT` — exact `paid_at` preserved on retry (`duplicate:true`), conflicting payload (`409`), expired replay (`401`), second event on paid order (`409`), rollback without poisoning subsequent valid event, 8-thread concurrent duplicate webhook delivery
  - `PaymentOrderIntegrationIT` — unpaid/pending/failed payment blocks `PLACED -> ACCEPTED` (`409 PAYMENT_REQUIRED`)
- Live Docker Compose (`prod` profile, `PAYMENT_WEBHOOK_SECRET` via env): wrong secret `401`, expired `401`, tampered body `401`, wrong amount `400`, payload conflict `409`, valid `200 duplicate:false`, retry `200 duplicate:true`.

## 4. Residual Limitation

- `WebhookSignatureService` validates against a single active `PAYMENT_WEBHOOK_SECRET`. Zero-downtime dual-secret rotation is not yet implemented.
- Missing payment records return `404` intentionally; evaluators must call `POST /api/payments/initiate` first.
