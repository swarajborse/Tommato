# Phase 3 Repository Analysis & Design — Payment Webhook, HMAC Verification & Replay Protection

## 1. Existing Payment-Related Implementation

Phase 1 and Phase 2 (commits `788744e` through `fd1d21b` on `main`) established identity/JWT RBAC and idempotent order management:
- **Existing Baseline:** `.\mvnw.cmd -B verify` passed cleanly prior to Phase 3 (**32 / 32 unit tests** and **29 / 29 PostgreSQL Testcontainers integration tests**).
- **Payment Boundary in Phase 2:**
  - `com.tomato.order.service.OrderPaymentEligibilityChecker` defines `PaymentEligibilityStatus checkAcceptanceEligibility(UUID orderId)`.
  - `com.tomato.order.enums.PaymentEligibilityStatus` defines `PAID`, `PENDING`, `FAILED`, and `NOT_FOUND`.
  - `Phase2UnpaidOrderEligibilityChecker` returns `NOT_FOUND`, ensuring orders cannot transition `PLACED -> ACCEPTED` without payment.
- **No Persistent Payment Schema Yet:** `V1__initial_schema.sql` and `V2__order_management.sql` contain no `payments` or `payment_webhook_events` tables.

---

## 2. Order–Payment Integration Points

- **Authorization & Security (`SecurityConfig`):**
  - `POST /api/payments/webhook` must be permitted without JWT authentication because it is invoked by the payment provider; authenticity is enforced exclusively by HMAC-SHA256 signature verification and timestamp tolerance on the raw request body.
  - Customer-facing payment endpoints (`POST /api/payments/initiate`, `GET /api/payments/orders/{orderId}`) remain protected by Spring Security JWT authentication and role/ownership checks.
- **Avoiding Circular Dependencies:**
  - `com.tomato.payment` depends on `com.tomato.order` (`Order`, `OrderRepository`, `OrderStatus`, `OrderPaymentEligibilityChecker`, `PaymentEligibilityStatus`).
  - `com.tomato.order` does **not** depend on `com.tomato.payment`; `OrderStatusService` continues calling the `OrderPaymentEligibilityChecker` interface, which `DatabaseOrderPaymentEligibilityChecker` implements using `PaymentRepository`.
- **State Machine Preservation:**
  - Verified `payment.succeeded` webhooks transition the `Payment` entity (`PENDING -> SUCCEEDED` with `paid_at`) and make the order eligible for acceptance (`PaymentEligibilityStatus.PAID`), while leaving `orders.status` as `PLACED`. Restaurant acceptance (`PLACED -> ACCEPTED`) and rider assignment remain separate steps.

---

## 3. Database Changes Required (`V3__payment_management.sql`)

A new additive Flyway migration `src/main/resources/db/migration/V3__payment_management.sql` (`V1` and `V2` untouched) will add:

1. **`payments`:**
   - `id` (UUID PK), `order_id` (UUID NOT NULL FK -> `orders.id`), `provider` (`VARCHAR(50)`), `provider_payment_id` (`VARCHAR(128)`, nullable), `amount` (`NUMERIC(12,2) > 0`), `currency` (`VARCHAR(3)`), `status` (`PENDING | SUCCEEDED | FAILED`), `created_at`, `updated_at`, `paid_at` (`TIMESTAMPTZ`, non-null when `SUCCEEDED`).
   - Indexes & unique constraints:
     - `idx_payments_order_id` on `order_id`
     - Partial unique index `uq_payments_order_succeeded` on `(order_id) WHERE status = 'SUCCEEDED'` (prevents multiple successful payments per order)
     - Partial unique index `uq_payments_provider_payment_id` on `(provider_payment_id) WHERE provider_payment_id IS NOT NULL`
2. **`payment_webhook_events`:**
   - `id` (UUID PK), `provider_event_id` (`VARCHAR(128) UNIQUE`), `event_type`, `payload_hash` (SHA-256 hex), `processing_status` (`RECEIVED | PROCESSING | PROCESSED | FAILED`), `received_at`, `processed_at`, `failure_reason`.
3. **`payment_webhook_attempts`:**
   - Audit log of webhook verification outcomes (`PROCESSED`, `DUPLICATE_ACKNOWLEDGED`, `SIGNATURE_MISSING`, `SIGNATURE_MALFORMED`, `SIGNATURE_INVALID`, `TIMESTAMP_EXPIRED`, `TIMESTAMP_FUTURE`, `PAYLOAD_CONFLICT`, `VALIDATION_FAILED`, `PROCESSING_FAILED`) without storing secrets, raw signatures, or sensitive payload bodies.

---

## 4. Webhook Security & Signature Verification Design

- **Raw Body First:** `PaymentWebhookController` reads raw HTTP body bytes (`byte[]`) prior to any JSON parsing.
- **Header Format:** `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>`.
- **Verification Steps in `WebhookSignatureService`:**
  1. Reject missing or malformed `X-Signature` header (`401 INVALID_WEBHOOK_SIGNATURE`).
  2. Parse `t` (Unix epoch seconds) and `v1` (64-char hex digest).
  3. Validate `t` against server UTC `Clock` and `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` (default `300` seconds): reject both expired (`now - t > tolerance`) and excessively future (`t - now > tolerance`) timestamps.
  4. Compute `HMAC-SHA256(PAYMENT_WEBHOOK_SECRET, "<t>." + rawBodyBytes)` using `javax.crypto.Mac`.
  5. Compare digests using `MessageDigest.isEqual` (constant-time comparison).
  6. Never log `PAYMENT_WEBHOOK_SECRET`, full `v1` signatures, or raw sensitive payloads.

---

## 5. Replay Prevention & Idempotency Strategy

- **Two-Layer Defense:**
  1. **Timestamp Tolerance Window:** Rejects stale signed payloads outside `±PAYMENT_WEBHOOK_TOLERANCE_SECONDS`.
  2. **Durable Event ID Uniqueness:** `payment_webhook_events.provider_event_id` unique constraint prevents processing the same event twice within the tolerance window.
- **Concurrency & Transaction Safety:**
  - `PaymentWebhookService` coordinates outside a transaction so `WebhookProcessingTxService` claims `provider_event_id` and locks/updates `payments` inside a single `Propagation.REQUIRES_NEW` transaction.
  - Concurrent duplicate deliveries serialize on `uq_payment_webhook_events_provider_event_id`; the loser rolls back cleanly, resolves the committed event in a fresh read-only lookup, acknowledges (`200`) if `payload_hash` matches, or rejects (`409`) and logs a `PAYLOAD_CONFLICT` security audit attempt if `payload_hash` differs.
  - Validation checks ensure `BigDecimal` amount matches both `payment.amount` and `order.total`, currency matches, order is `PLACED`, and no prior `SUCCEEDED` payment exists on the order.

---

## 6. Testing Strategy

- **Unit tests:** `WebhookSignatureServiceTest` (valid, tampered body, wrong secret, missing/malformed/non-hex signatures, expired & future timestamps with fixed `Clock`), `MockPaymentProviderTest`, `PaymentServiceUnitTest`.
- **PostgreSQL Testcontainers Integration tests:**
  - `PaymentDatabaseFoundationIT`: V3 Flyway migration, partial unique indexes (`uq_payments_order_succeeded`, `uq_payments_provider_payment_id`), `uq_payment_webhook_events_provider_event_id`, FK enforcement.
  - `PaymentWebhookSecurityIT`: Raw-body HMAC verification, modified whitespace/body rejection, expired/future timestamp rejection, invalid amount/currency, unknown order, missing payment, unsupported events, and `payment_webhook_attempts` audit rows.
  - `PaymentWebhookIdempotencyAndConcurrencyIT`: Duplicate replay acknowledgement, conflicting payload rejection (`409`), and multi-threaded concurrent webhook delivery (`ExecutorService` + `CountDownLatch`) verifying single payment settlement.
  - `PaymentOrderIntegrationIT`: Full end-to-end flow (`POST /api/orders` -> unpaid `ACCEPTED` fails `409` -> `POST /api/payments/initiate` (`PENDING`) -> unpaid `ACCEPTED` still fails -> signed `payment.succeeded` webhook -> `PLACED -> ACCEPTED` succeeds by restaurant, no auto-rider assignment, customer cannot pay/accept directly) + full Phase 1 and Phase 2 regression suite.
