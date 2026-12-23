# Phase 3 Implementation Report — Tomato Live Backend

## 1. Implemented Modules & Files

Extended the `com.tomato` modular monolith with `com.tomato.payment` and supporting configuration, security, test suites, and tooling while preserving all Phase 1 and Phase 2 behavior:

- **Database Migration:**
  - `src/main/resources/db/migration/V3__payment_management.sql`: Creates `payments`, `payment_webhook_events`, and `payment_webhook_attempts` with UUID PKs, foreign key `fk_payments_order` (`ON DELETE RESTRICT`), `CHECK` constraints (`amount > 0`, `currency ~ '^[A-Z]{3}$'`, `status IN ('PENDING', 'SUCCEEDED', 'FAILED')`, `paid_at IS NOT NULL` when `SUCCEEDED`), `idx_payments_order_id`, partial unique indexes `uq_payments_order_succeeded` and `uq_payments_provider_payment_id`, and unique constraint `uq_payment_webhook_events_provider_event_id`.
- **Entities & Repositories (`com.tomato.payment.entity`, `com.tomato.payment.repository`):**
  - `Payment`, `PaymentWebhookEvent`, `PaymentWebhookAttempt`
  - `PaymentRepository` (including `@Lock(LockModeType.PESSIMISTIC_WRITE)` query `findByOrderIdForUpdate`), `PaymentWebhookEventRepository`, `PaymentWebhookAttemptRepository`
- **Enums, Exceptions, DTOs & Mapper:**
  - `PaymentStatus` (`PENDING`, `SUCCEEDED`, `FAILED`), `WebhookProcessingStatus` (`RECEIVED`, `PROCESSING`, `PROCESSED`, `FAILED`), `WebhookAttemptOutcome`
  - `InvalidWebhookSignatureException` (`401 INVALID_WEBHOOK_SIGNATURE`), `WebhookPayloadConflictException` (`409 WEBHOOK_PAYLOAD_CONFLICT`), `PaymentProcessingConflictException` (`409 PAYMENT_CONFLICT`), `WebhookVerificationException`
  - `InitiatePaymentRequest`, `PaymentInitiationResult`, `PaymentResponse`, `PaymentWebhookEventRequest`, `WebhookAckResponse`, `PaymentMapper`
- **Payment Provider, Signature Verification, Webhook Processing & Order Integration:**
  - `PaymentProvider` + `MockPaymentProvider`: Replaceable mock provider initiating pending payment records without card/banking storage.
  - `PaymentService`: Customer-owned `initiatePayment` (using server-calculated `orders.total` and `orders.currency`) and owner/admin-scoped `getLatestPaymentForOrder`.
  - `WebhookSignatureService` + `PaymentWebhookProperties` + `TimeConfig`: Raw-body HMAC-SHA256 verification over `<t>.<rawBody>`, strict timestamp freshness checks against `PAYMENT_WEBHOOK_TOLERANCE_SECONDS`, and constant-time digest comparison via `MessageDigest.isEqual`.
  - `PaymentWebhookService`, `WebhookProcessingTxService` (`Propagation.REQUIRES_NEW`), `WebhookAttemptAuditService` (`Propagation.REQUIRES_NEW`)
  - `DatabaseOrderPaymentEligibilityChecker`: Implements `OrderPaymentEligibilityChecker` against PostgreSQL `payments` (removing `Phase2UnpaidOrderEligibilityChecker`).
  - `PaymentController` (`POST /api/payments/initiate`, `GET /api/payments/orders/{orderId}`) and `PaymentWebhookController` (`POST /api/payments/webhook` reading `byte[] rawBody`).
  - Configuration & tooling: `SecurityConfig`, `StartupSecretsValidator`, `OpenApiConfig`, `application.yml`, `.env.example`, `docker-compose.yml`, and raw-body signing script `scripts/sign-webhook.sh`.

---

## 2. Webhook Security, Replay Protection & Idempotency

1. **Raw Body Signature Verification:** `PaymentWebhookController` reads raw HTTP request bytes (`byte[] rawBody`) before JSON deserialization. `WebhookSignatureService` parses `X-Signature: t=<unix_seconds>,v1=<hex_hmac_sha256>` and verifies `HMAC-SHA256(PAYMENT_WEBHOOK_SECRET, "<t>." + rawBody)` with `MessageDigest.isEqual`.
2. **Replay & Timestamp Window:** Timestamps older or newer than `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` (default `300` seconds) relative to server UTC `Clock` fail with **HTTP 401 (`INVALID_WEBHOOK_SIGNATURE`)** before payload parsing or event lookup executes.
3. **Durable Event Idempotency & Payload Conflict Protection:** `PaymentWebhookService` computes the SHA-256 hex digest of `rawBody` (`payload_hash`).
   - Identical `(provider_event_id, payload_hash)` within tolerance returns **HTTP 200** with `duplicate: true` without re-mutating payment state.
   - Reusing an existing `provider_event_id` with a different `payload_hash` rejects with **HTTP 409 (`WEBHOOK_PAYLOAD_CONFLICT`)** and records `PAYLOAD_CONFLICT` in `payment_webhook_attempts`.
   - Concurrent deliveries race on `uq_payment_webhook_events_provider_event_id` inside `Propagation.REQUIRES_NEW`; losers roll back cleanly, read the committed event row, and return `200 duplicate:true` or `409`.
4. **Transaction & Deadlock Safety:** `PaymentService.initiatePayment` and `WebhookProcessingTxService` acquire pessimistic row locks in a consistent `orders -> payments` order. Failed validations roll back `REQUIRES_NEW` so `payments` never become `SUCCEEDED` prematurely, while `recordFailedEventIfAbsent` and `WebhookAttemptAuditService` persist diagnostic metadata without logging secrets, full signatures, or sensitive bodies.

---

## 3. Order–Payment Integration Boundary

- `com.tomato.payment` implements `com.tomato.order.service.OrderPaymentEligibilityChecker` via `DatabaseOrderPaymentEligibilityChecker`; `com.tomato.order` does not depend back on `com.tomato.payment`.
- Orders with `NOT_FOUND`, `PENDING`, or `FAILED` payments remain blocked from `PLACED -> ACCEPTED` (`409 PAYMENT_REQUIRED`).
- Verified `payment.succeeded` webhooks transition the `PENDING` payment to `SUCCEEDED`, set `paid_at`, and keep `orders.status` as `PLACED` — restaurant acceptance and rider assignment remain independent transitions.
- Unsupported webhook event types are acknowledged as `IGNORED` without altering payment or order state.

---

## 4. Automated Tests & Live Verification Results

### Maven Clean Verify (`.\mvnw.cmd -B clean verify`)
- **Unit Tests (Surefire):** **45 / 45 passed** (0 failures, 0 errors, 0 skipped)
  - Phase 3 unit suites: `WebhookSignatureServiceTest` (7), `PaymentServiceUnitTest` (4), `MockPaymentProviderTest` (1), plus webhook/secret checks in `StartupSecretsValidatorTest` (4)
  - Phase 1 & 2 regression unit suites: `AdminBootstrapServiceTest` (4), `ApiResponseTest` (2), `ValidatorsTest` (2), `OrderPricingServiceTest` (2), `OrderRequestHashServiceTest` (2), `OrderServiceIdempotencyUnitTest` (3), `OrderStateMachineTest` (2), `OrderStatusServicePaymentEligibilityTest` (3), `AuthServiceTest` (5), `JwtServiceTest` (4)
- **Integration Tests (Failsafe + Testcontainers `postgres:16-alpine`):** **38 / 38 passed** (0 failures, 0 errors, 0 skipped)
  - Phase 3 integration suites: `PaymentDatabaseFoundationIT` (2), `PaymentOrderIntegrationIT` (2), `PaymentWebhookSecurityIT` (2), `PaymentWebhookIdempotencyAndConcurrencyIT` (3, including 8-thread concurrent duplicate webhook test & rollback checks)
  - Phase 1 & 2 regression integration suites: `OpenApiAndSwaggerIT` (2, verifying `/api/payments/*` paths), `ValidationAndErrorHandlingIT` (2), `FlywayFoundationIT` (6, verifying `v3`), `JpaPersistenceIT` (2), `OrderDatabaseFoundationIT` (2), `OrderAuthorizationIT` (1), `OrderCreationAndIdempotencyIT` (4), `OrderStateMachineAndPaymentIT` (4), `AuthenticationIT` (3), `RoleAuthorizationIT` (3)

### Live Packaged JAR Verification (`docker compose up -d --wait postgres` + `tomato-live-0.1.0-SNAPSHOT.jar`)
- Flyway applied all 3 migrations cleanly (`now at version v3`); `/actuator/health` returned `200 UP`.
- Registered customer and restaurant (`201`), created two orders (`201`), confirmed unpaid `PLACED -> ACCEPTED` rejection both before (`409 PAYMENT_REQUIRED`) and during `PENDING` payment (`409`), initiated `PENDING` payments (`201`), confirmed tampered body rejection (`401`), expired timestamp rejection (`401`), valid signed `payment.succeeded` settlement (`200`, `payStatus=SUCCEEDED`), subsequent restaurant acceptance (`200 ACCEPTED`), idempotent duplicate replay (`200 duplicate=true`), payload-conflict rejection (`409 WEBHOOK_PAYLOAD_CONFLICT`), 8 parallel duplicate webhooks (`1` primary, `7` duplicates, all `200`), and OpenAPI `/v3/api-docs` + Swagger `/swagger-ui/index.html` (`200`).
- Inspected stdout/stderr application logs: zero secret values leaked.

---

## 5. Known Limitations

- **Mock Payment Provider:** `MockPaymentProvider` simulates external gateway initiation only and does not process real cards, bank tokens, or refunds.
- **No Signature Key Rotation Window Yet:** `WebhookSignatureService` validates against a single active `PAYMENT_WEBHOOK_SECRET`; zero-downtime dual-secret rotation is deferred.
- **No Automatic Refund or Rider Dispatch Integration:** Order cancellation after `SUCCEEDED` payment and rider pickup/delivery transitions remain deferred to subsequent phases.
