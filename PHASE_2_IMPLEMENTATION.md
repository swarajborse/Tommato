# Phase 2 Implementation Report — Tomato Live Backend

## 1. Implemented Modules & Files

Extended the `com.tomato` modular monolith with `com.tomato.order` and supporting infrastructure while preserving all Phase 1 behavior:

- **Database Migration:**
  - `src/main/resources/db/migration/V2__order_management.sql`: Adds `orders`, `order_items`, `order_status_history`, and `order_idempotency` tables with UUID PKs, foreign keys, `CHECK` constraints, indexes (`customer_id`, `restaurant_id`, `status`, `created_at`, `(restaurant_id, status, created_at DESC)`), and `(customer_id, idempotency_key)` unique constraints.
- **Entities & Repositories (`com.tomato.order.entity`, `com.tomato.order.repository`):**
  - `Order`, `OrderItem`, `OrderStatusHistory`, `OrderIdempotency`
  - `OrderRepository` (including `@Lock(LockModeType.PESSIMISTIC_WRITE)` row-lock query `findByIdForUpdate`), `OrderItemRepository`, `OrderStatusHistoryRepository`, `OrderIdempotencyRepository`
- **Enums, Exceptions, DTOs & Mapper:**
  - `OrderStatus` (`PLACED`, `ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`), `PaymentEligibilityStatus` (`PAID`, `PENDING`, `FAILED`, `NOT_FOUND`)
  - `InvalidOrderStateTransitionException` (`409`), `OrderAcceptanceNotAllowedException` (`409`), `IdempotencyConflictException` (`409`), plus corresponding `ErrorCode` entries
  - `CreateOrderRequest`, `CreateOrderItemRequest`, `UpdateOrderStatusRequest`, `OrderResponse`, `OrderItemResponse`, `OrderStatusHistoryResponse`, `OrderMapper`
- **Services & Controller:**
  - `OrderPricingService` (`BigDecimal` server-side subtotals/total, coordinate finiteness, ISO-4217 currency checks)
  - `OrderRequestHashService` (length-prefixed canonical SHA-256 hashing)
  - `OrderCreationTxService` (`REQUIRES_NEW` atomic creation of order, items, initial history, and idempotency record)
  - `OrderService` (non-transactional idempotency coordinator + conflict resolution + non-disclosing read access)
  - `OrderStateMachine` (centralized transition matrix)
  - `OrderPolicyProperties` (configurable cancellation policy under `app.order`)
  - `OrderPaymentEligibilityChecker` + `Phase2UnpaidOrderEligibilityChecker` (safe Phase 3 integration boundary)
  - `OrderStatusService` (pessimistically locked atomic status transition + audit history)
  - `OrderController` (`POST /api/orders`, `GET /api/orders/{id}`, `GET /api/orders/{id}/history`, `POST /api/orders/{id}/status`) + OpenAPI documentation

---

## 2. Order State Machine & Cancellation Policy

- **Lifecycle:** `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`
- **Cancellation Rules:**
  - `PLACED -> CANCELLED`: Permitted for owning `CUSTOMER` and `ADMIN` (with reason).
  - `ACCEPTED -> CANCELLED`: Permitted for owning `CUSTOMER` (per `allow-customer-cancel-after-accept=true`) and `ADMIN`.
  - `READY -> CANCELLED`: Prohibited for `CUSTOMER` (`409`); permitted only for `ADMIN` when configured (`allow-admin-cancel-when-ready-before-dispatch=true`) and unassigned.
  - `PICKED_UP -> CANCELLED`, `DELIVERED -> CANCELLED`, and any transition out of `DELIVERED` or `CANCELLED`: Rejected with **HTTP 409**.
  - Illegal state jumps (`PLACED -> READY`, `PLACED -> DELIVERED`, `READY -> PLACED`, `DELIVERED -> ACCEPTED`, `CANCELLED -> ACCEPTED`): Rejected with **HTTP 409**.

---

## 3. Idempotency & Concurrency Design

1. `POST /api/orders` requires a non-blank `Idempotency-Key` header (`<= 128` chars) scoped to the authenticated `CUSTOMER`.
2. `OrderRequestHashService` computes a length-prefixed SHA-256 hash over normalized `restaurant_id`, `currency`, trimmed `delivery_address`, canonical coordinates, and item snapshots (`item_name`, `quantity`, `unit_price` scaled to 2 decimals).
3. `OrderCreationTxService.createOrderAtomically` inserts `orders`, `order_items`, initial `order_status_history`, and `order_idempotency` inside `Propagation.REQUIRES_NEW`.
4. Concurrent identical requests are serialized by PostgreSQL's `(customer_id, idempotency_key)` unique constraints; losers roll back cleanly, hit `OrderService`'s `DataIntegrityViolationException` handler, and read the committed order (`201` replay on matching hash, `409 IDEMPOTENCY_CONFLICT` on mismatch).
5. `OrderStatusService.transitionStatus` acquires `SELECT ... FROM orders WHERE id = ? FOR UPDATE` (`PESSIMISTIC_WRITE`) exclusively on the target `orders` row, verifying role, ownership, transition legality, cancellation policy, and payment eligibility before flushing `orders` and inserting `order_status_history` atomically.

---

## 4. Payment Eligibility Boundary

- `OrderPaymentEligibilityChecker.checkAcceptanceEligibility(UUID orderId)` decouples Phase 2 order acceptance from Phase 3 payment processing.
- `Phase2UnpaidOrderEligibilityChecker` returns `PaymentEligibilityStatus.NOT_FOUND` because no payment table exists yet.
- Neither `RESTAURANT` nor `ADMIN` can accept an order (`PLACED -> ACCEPTED`) unless eligibility is `PAID`; `NOT_FOUND`, `PENDING`, and `FAILED` all return **HTTP 409 (`PAYMENT_REQUIRED`)**.

---

## 5. Automated Tests & Verification Results

### Maven Clean Verify (`.\mvnw.cmd -B clean verify`)
- **Unit Tests (Surefire):** **32 / 32 passed** (0 failures, 0 errors, 0 skipped)
  - Phase 2 unit suites: `OrderPricingServiceTest` (2), `OrderRequestHashServiceTest` (2), `OrderServiceIdempotencyUnitTest` (3), `OrderStateMachineTest` (2), `OrderStatusServicePaymentEligibilityTest` (3)
  - Phase 1 regression unit suites: `AdminBootstrapServiceTest` (4), `ApiResponseTest` (2), `ValidatorsTest` (2), `StartupSecretsValidatorTest` (3), `AuthServiceTest` (5), `JwtServiceTest` (4)
- **Integration Tests (Failsafe + Testcontainers `postgres:16-alpine`):** **29 / 29 passed** (0 failures, 0 errors, 0 skipped)
  - Phase 2 integration suites: `OrderDatabaseFoundationIT` (2), `OrderCreationAndIdempotencyIT` (4, including 8-thread concurrent identical-key test & concurrent payload-conflict test), `OrderStateMachineAndPaymentIT` (4, including `@MockitoBean` payment eligibility tests & concurrent accept/cancel locking tests), `OrderAuthorizationIT` (1)
  - Phase 1 regression integration suites: `FlywayFoundationIT` (6), `JpaPersistenceIT` (2), `AuthenticationIT` (3), `RoleAuthorizationIT` (3), `ValidationAndErrorHandlingIT` (2), `OpenApiAndSwaggerIT` (2)

### Live Verification Summary
Executed packaged JAR against live PostgreSQL 16 (`docker compose up -d postgres`):
- Verified Flyway applied both `V1` and `V2` cleanly (`now at version v2`).
- Verified `POST /api/orders` (`201`, client-tampered `total` ignored, server computed `600.00`), idempotent replay (returned same UUID, `SELECT count(*) FROM orders` = `1`), conflicting payload (`409`), unpaid acceptance block (`409 PAYMENT_REQUIRED`), invalid transition (`409 INVALID_ORDER_STATE`), non-owner `GET` (`404`), customer cancellation (`200`), `GET /api/orders/{id}/history` (`200`), `/docs` (`200`), and `/v3/api-docs` (`200`).

---

## 6. Known Limitations

- **Provisional Client-Supplied Item Snapshots:** Restaurant menu/catalogue management is out of scope for Phase 2; item names and `unit_price` values come from client payloads and must be validated against a trusted restaurant menu catalogue prior to production payment flows.
- **Unpaid Acceptance by Default:** Until Phase 3 wires real payment records into `OrderPaymentEligibilityChecker`, live runtime calls to transition `PLACED -> ACCEPTED` reject with `409 PAYMENT_REQUIRED` by design.
- **Rider Dispatch Transitions Deferred:** `PICKED_UP` and `DELIVERED` transitions are modeled in the state machine and locked down until Phase 5/6 rider assignment is implemented.
