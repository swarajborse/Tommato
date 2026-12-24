# Phase 5 Repository Analysis & Design — Asynchronous Dispatch Engine, Rider Offers & Concurrency Safety

## 1. Existing Order, Payment & Rider Architecture

- **Baseline Verification (`.\mvnw.cmd -B verify`):** Passed cleanly prior to Phase 5 changes:
  - **Surefire Unit Tests:** `55 / 55` passed (`0` failures, `0` errors, `0` skipped)
  - **Failsafe Integration Tests (PostgreSQL 16 + Redis 7 Testcontainers):** `46 / 46` passed (`0` failures, `0` errors, `0` skipped)
- **Order Module (`com.tomato.order`):**
  - `OrderStateMachine` defines `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` plus `CANCELLED`.
  - `OrderStatusService.transitionStatus` acquires `SELECT ... FOR UPDATE` on `orders`, verifies payment eligibility (`DatabaseOrderPaymentEligibilityChecker` backed by PostgreSQL `payments`), enforces ownership and cancellation policy, and persists `order_status_history`. Currently blocks `PICKED_UP` and `DELIVERED` until Phase 5 assignment exists, and expects `403` when an unassigned rider attempts order access (`OrderAuthorizationIT`) or transition (`OrderStateMachineAndPaymentIT`).
  - `Restaurant` stores `latitude` and `longitude` (`DOUBLE PRECISION`, nullable with coordinate-pair constraint). Dispatch must handle missing restaurant coordinates safely without fabricating coordinates.
- **Rider & Redis Module (`com.tomato.rider`):**
  - `V4` already added `assigned_order_count`, `availability_status` (`AVAILABLE`, `BUSY`, `OFFLINE`), `operationally_available`, `last_seen_at`, and `CHECK (assigned_order_count <= capacity)`.
  - `RiderLocationQueryService.findNearbyAvailableRiders` executes Redis 7 `GEOSEARCH`, checks heartbeat freshness, and confirms durable PostgreSQL active/operational/capacity state without full-table PostgreSQL scans.
  - `SchedulingConfig` (`@EnableScheduling`) and `TimeConfig` (`Clock.systemUTC()`) are already in place and reused across dispatch and timeout sweeps.

---

## 2. Queue Technology & Transactional Outbox Rationale

- **Chosen Pattern:** **PostgreSQL Transactional Outbox (`dispatch_outbox_events`) + `@TransactionalEventListener(phase = AFTER_COMMIT)` `@Async` Fast-Path + Scheduled `FOR UPDATE SKIP LOCKED` Recovery Poller.**
- **Why this fits Tomato Live best:**
  1. **Zero Lost Events Across Crashes:** `OrderStatusService` persists `orders.status = READY`, creates `dispatch_workflows`, and inserts `dispatch_outbox_events` (`dedupe_key = 'ORDER_READY:' || order_id`) inside the **same PostgreSQL ACID transaction**.
  2. **Non-Blocking HTTP Request Thread:** Nearby Redis `GEOSEARCH`, offer creation, and retries never run synchronously on the restaurant `POST /api/orders/{id}/status` HTTP thread.
  3. **Crash & Transient Redis Recovery:** If the JVM stops after commit before the `@Async` task starts, or Redis temporarily fails (`503`), the outbox event stays `PENDING` in PostgreSQL with `next_attempt_at` backoff and is safely picked up via `SELECT ... FOR UPDATE SKIP LOCKED` across worker instances.
  4. **Simplicity & Determinism:** Reuses PostgreSQL transactional guarantees directly without introducing Kafka operational complexity in a single-city modular monolith.

---

## 3. Dispatch Workflow Lifecycle

Table `dispatch_workflows` enforces one durable workflow per order (`UNIQUE (order_id)`):
- **`PENDING`:** Eligible `READY` order queued for nearest-rider offer selection.
- **`OFFERING`:** Active `PENDING` rider offer exists for this order; waiting on accept/reject/timeout.
- **`ASSIGNED`:** Rider atomically accepted offer; `orders.assigned_rider_id` populated. Terminal for dispatch unless cancelled before pickup.
- **`EXHAUSTED`:** No eligible riders remain (or `max_attempts` / missing coordinates); preserves safe retryability via `next_retry_at` cooldown rather than a tight infinite loop.
- **`CANCELLED`:** Order transitioned out of `READY` (e.g., admin cancellation) before rider assignment/pickup.

---

## 4. Offer Lifecycle (`dispatch_offers`)

- Fields: `id`, `workflow_id`, `order_id`, `rider_id`, `status` (`PENDING`, `ACCEPTED`, `REJECTED`, `EXPIRED`, `CANCELLED`), `attempt_number`, `created_at`, `expires_at`, `responded_at`.
- Partial unique index `uq_dispatch_offers_one_pending_per_order` (`WHERE status = 'PENDING'`) ensures at most one active offer per order at any instant.
- Partial unique index `uq_dispatch_offers_one_accepted_per_order` (`WHERE status = 'ACCEPTED'`) ensures an order can never have two accepted offers.
- Configurable properties under `tomato.dispatch.*`: `search-radius-km=5`, `offer-timeout-seconds=30`, `max-attempts=10`, `outbox-poll-interval-ms=1000`, `expiration-check-interval-ms=2000`, `exhausted-retry-delay-seconds=30`.

---

## 5. Concurrency & Deadlock Prevention Strategy

1. **Global Lock Hierarchy:** Every multi-entity transaction acquires PostgreSQL `FOR UPDATE` row locks strictly in the order:
   **`orders` -> `dispatch_workflows` -> `dispatch_offers` -> `riders`**.
   This prevents deadlocks between offer creation, offer acceptance, offer rejection, timeout sweeps, and admin order cancellation.
2. **External Calls Outside DB Locks:** Redis `GEOSEARCH` (`findNearbyAvailableRiders`) during dispatch and Redis online check (`isRiderOnline`) before acceptance execute **before** acquiring PostgreSQL pessimistic locks, preventing pool exhaustion during slow network calls.
3. **Database-Enforced Capacity & Uniqueness:**
   - Rider acceptance locks `Order`, `DispatchWorkflow`, `DispatchOffer`, and `Rider`, re-checks `offer.status == PENDING`, `now < offer.expiresAt`, `order.status == READY`, `order.assignedRider == null`, `payment == PAID`, and `rider.assignedOrderCount < rider.capacity`, and atomically commits assignment (`assigned_order_count + 1`, `BUSY` when full).
   - PostgreSQL `CHECK (assigned_order_count <= capacity)` guarantees two concurrent offers can never consume the rider's final capacity slot.
4. **Idempotent Capacity Release:** Transitioning an assigned order to `DELIVERED` (or `CANCELLED` if cancelled after assignment) decrements `assigned_order_count` once guarded by `orders.capacity_released = FALSE -> TRUE`.

---

## 6. Failure & Retry Handling

- **Duplicate `READY` / `OFFER_EXPIRED` / `OFFER_REJECTED` signals:** Guarded by `uq_dispatch_outbox_dedupe_key` and locked workflow state verification (`ASSIGNED`/`CANCELLED` workflows ignore spurious retries).
- **Missing or Incomplete Restaurant Coordinates:** Worker logs structured warning, marks workflow `EXHAUSTED`, and does not fabricate coordinates or assign an arbitrary rider.
- **Transient Redis Failure During Discovery:** Worker increments `retry_count` on the outbox event and schedules exponential backoff via `next_attempt_at` (marking `DEAD_LETTER` only after exhausting technical retries).
- **Late Acceptance Race:** `acceptOffer` explicitly checks server UTC `Clock` (`now.isBefore(offer.getExpiresAt())`) inside the locked transaction and fails with `409 CONFLICT` even if the expiration sweep has not yet marked the offer `EXPIRED`.

---

## 7. Testing Strategy

- **Unit Tests:** Nearest candidate selection, offline/inactive/full-capacity/attempted-rider exclusions, expiration timestamp math, eligibility checks, rejection handling, exhausted/no-rider handling.
- **Integration Tests (PostgreSQL 16 + Redis 7):** `READY` async dispatch trigger, HTTP latency independence (dispatch doesn't block HTTP `READY` call), `GET /api/riders/{id}/offers` (own only, no PII leakage), `POST .../accept`, `POST .../reject` cascading to next nearest rider, clock-driven 30s expiration cascading to next rider, missing-restaurant-coords & no-rider exhaustion, `READY -> PICKED_UP -> DELIVERED` capacity release & duplicate release prevention.
- **Real Database Concurrency Tests (`ExecutorService` + `CountDownLatch` on PostgreSQL):**
  1. Two callers accepting the same offer concurrently.
  2. Two competing offers/workers attempting to assign the same order.
  3. Two different orders competing for one rider's final capacity slot.
  4. Multiple workers racing on the same dispatch outbox event.
  5. Acceptance racing with expiration sweep.
  6. Duplicate `READY` dispatch triggers.
  7. Two expiration workers racing on the same pending offer.
- **Regression:** Full Phase 1–4 suite (`55` unit + `46` integration tests) continues passing without weakening assertions.
