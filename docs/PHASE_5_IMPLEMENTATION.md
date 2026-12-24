# Phase 5 Implementation Report — Asynchronous Dispatch Engine, Rider Offers & Concurrency Safety

## 1. Summary

Phase 5 implemented the asynchronous dispatch engine, durable rider offer lifecycle (`PENDING -> ACCEPTED / REJECTED / EXPIRED / CANCELLED`), background offer expiration with nearest-rider cascade, strict PostgreSQL row-level locking and database constraint safety, assigned-rider order progression (`READY -> PICKED_UP -> DELIVERED`) with idempotent capacity release, Micrometer dispatch metrics, concurrency integration tests, and updated architecture/API documentation.

All **65 unit tests** and **56 Testcontainers PostgreSQL + Redis 7 integration tests** (including **7 multi-threaded PostgreSQL concurrency scenarios** in `DispatchConcurrencyIT`) pass without skips or failures after all code edits, and live Docker Compose HTTP verification passed end-to-end.

---

## 2. Architecture & Outbox Flow

```text
Restaurant
    |
    | Order becomes READY
    v
Order Service
    |
    | Save READY + Outbox Event
    v
Database
    |
    v
Async Dispatch Worker
    |
    | Find nearest eligible rider
    v
Redis GEO + Rider Service
    |
    v
Create 30-second Offer
    |
    v
Rider
    |
    +---- Accept ----> Atomic Assignment Transaction
    |
    +---- Reject ----> Next Rider
    |
    +---- Timeout ---> Expire Offer ---> Next Rider
```

### Key Architectural Guarantees
1. **Non-Blocking `READY` HTTP Path:** `OrderStatusService` delegates to `OrderDispatchHook.onOrderReady`, which invokes `DispatchWorkflowService.enqueueOrderReadyDispatch` inside the same ACID PostgreSQL transaction (`dispatch_workflows` + `dispatch_outbox_events` with `ORDER_READY:{orderId}` dedupe key). Redis `GEOSEARCH` never runs in the HTTP request thread.
2. **At-Least-Once Worker Wakeup + Recovery:** `DispatchOutboxListener` (`@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` + `@Async("dispatchTaskExecutor")`) immediately processes committed events, while `DispatchWorkerScheduler` polls due `PENDING` / lease-expired events via PostgreSQL `FOR UPDATE SKIP LOCKED` and schedules cooldown retries on `EXHAUSTED` workflows.
3. **No DB Locks Held During Redis I/O:** `DispatchWorkerService` reads eligibility in a short read-only transaction, executes Redis `GEOSEARCH` (`RiderLocationQueryService`) outside any PostgreSQL lock, then acquires pessimistic PostgreSQL locks (`SELECT ... FOR UPDATE`) to atomically create an offer or transition to `EXHAUSTED`.
4. **Global Deadlock-Free Lock Order:** Multi-row write transactions lock strictly in order: **`orders -> dispatch_workflows -> dispatch_offers -> riders`**.

---

## 3. Database Changes (`V5__dispatch_engine.sql`)

Created additive migration [V5__dispatch_engine.sql](file:///e:/TTomato/src/main/resources/db/migration/V5__dispatch_engine.sql) without altering `V1`–`V4`:
- **`orders` extensions:** `assigned_rider_id` (`FK -> riders.id`), `assigned_at`, `capacity_released` (`NOT NULL DEFAULT FALSE`), check constraint `chk_orders_assigned_at_pair`, index `idx_orders_assigned_rider_status`.
- **`dispatch_workflows`:** One row per order (`uq_dispatch_workflows_order`), tracks `PENDING`, `OFFERING`, `ASSIGNED`, `EXHAUSTED`, `CANCELLED`, `current_attempt`, `max_attempts`, `round_started_at`, `next_retry_at`.
- **`dispatch_offers`:** Tracks per-rider 30s offers (`PENDING`, `ACCEPTED`, `REJECTED`, `EXPIRED`, `CANCELLED`), unique per `(workflow_id, attempt_number)` (`uq_dispatch_offers_workflow_attempt`), **partial unique index `uq_dispatch_offers_one_pending_per_order` (`WHERE status = 'PENDING'`)**, **partial unique index `uq_dispatch_offers_one_accepted_per_order` (`WHERE status = 'ACCEPTED'`)**.
- **`dispatch_outbox_events`:** Durable outbox with unique `dedupe_key` (`uq_dispatch_outbox_dedupe_key`), lease timestamps (`locked_until`), retries, and statuses (`PENDING`, `PROCESSING`, `PROCESSED`, `FAILED`).
- **`dispatch_history`:** Chronological audit trail (`WORKFLOW_CREATED`, `OFFER_CREATED`, `OFFER_ACCEPTED`, `OFFER_REJECTED`, `OFFER_EXPIRED`, `OFFER_CANCELLED`, `WORKFLOW_EXHAUSTED`, `WORKFLOW_RETRY`, `WORKFLOW_CANCELLED`, `DISPATCH_SKIPPED`).

---

## 4. APIs Implemented

| Method & Path | Role / Auth | Behavior |
|---|---|---|
| `GET /api/riders/{id}/offers` | `RIDER` (own ID only) | Returns active non-expired `PENDING` offers (`offers[].offer_id`, `offers[].order_id`, restaurant location, delivery coordinates) without customer PII. |
| `POST /api/riders/{id}/offers/{offerId}/accept` | `RIDER` (own offer only) | Verifies online heartbeat in Redis, then atomically locks `orders -> dispatch_workflows -> dispatch_offers -> riders`, enforces `now < expires_at`, `PAID`, `READY`, unassigned order, `assigned_order_count < capacity`. Late or duplicate accept returns `409` (`OFFER_EXPIRED` / `DISPATCH_CONFLICT`). |
| `POST /api/riders/{id}/offers/{offerId}/reject` | `RIDER` (own offer only) | Additional convenience API. Atomically marks offer `REJECTED`, excludes rider for this order, and enqueues `OFFER_REJECTED:{offerId}` outbox event for the next nearest eligible rider. |
| `POST /api/orders/{id}/status` *(extended)* | `CUSTOMER`, `RESTAURANT`, assigned `RIDER`, `ADMIN` | Extended Phase 2 state machine so assigned `RIDER` (or `ADMIN` if assigned) can transition `READY -> PICKED_UP -> DELIVERED`, releasing rider capacity once (`capacity_released`) on `DELIVERED` or post-assignment `CANCELLED`. Unassigned rider calls still return `403`. |
| `GET /api/orders/{id}` *(extended)* | Owning `CUSTOMER`/`RESTAURANT`, assigned `RIDER`, `ADMIN` | Allows assigned `RIDER` to inspect assigned order; unassigned rider receives `403`. |
| `GET /api/admin/dispatch/orders/{orderId}` | `ADMIN` | Additional inspection endpoint returning workflow state, offers, and `dispatch_history`. |

---

## 5. Observability

Added `DispatchMetrics` Micrometer instruments (`tomato.dispatch.events.received`, `tomato.dispatch.attempts`, `tomato.dispatch.offers.created`, `tomato.dispatch.offers.accepted`, `tomato.dispatch.offers.rejected`, `tomato.dispatch.offers.expired`, `tomato.dispatch.exhausted`, `tomato.dispatch.failures`, `tomato.dispatch.conflicts`, `tomato.dispatch.latency`) plus structured operational logging across `DispatchWorkerService`, `RiderOfferService`, and `DispatchExpirationService` with zero logging of JWTs, secrets, or customer PII.

---

## 6. Automated Test Results

Executed `.\mvnw.cmd -B clean verify` against PostgreSQL 16 and Redis 7 Testcontainers:
- **Unit tests (Surefire):** **65 / 65 passed** (`0` failures, `0` errors, `0` skips)
  - New Phase 5 unit tests: `DispatchWorkerServiceTest` (`3`), `RiderOfferServiceTest` (`5`), `DispatchExpirationServiceTest` (`2`).
- **Integration tests (Failsafe):** **56 / 56 passed** (`0` failures, `0` errors, `0` skips)
  - New Phase 5 ITs:
    - `DispatchDatabaseFoundationIT` (`1`): V5 constraints, partial unique pending/accepted indexes, outbox `dedupe_key`.
    - `RiderOfferLifecycleIT` (`2`): async `READY` dispatch to nearest rider, reject -> next rider cascade, late accept `409 OFFER_EXPIRED`, expiration sweep cascade, accept -> `PICKED_UP -> DELIVERED` + capacity release, exhausted fallback when no riders online.
    - `DispatchConcurrencyIT` (`7`): all 7 multi-threaded PostgreSQL Testcontainers concurrency scenarios:
      1. Two callers & spoofed second rider racing on same offer (`200` + `409` + `403`).
      2. Competing offers / worker vs accept on same order (DB partial unique constraint + single assignment).
      3. Two `READY` orders racing for a rider's final capacity slot (`capacity=2`, `assigned=1` -> `200` + `409`, `assigned_order_count == 2`).
      4. Two workers racing on the same dispatch outbox event (single offer created via `FOR UPDATE SKIP LOCKED` & DB partial unique index).
      5. Acceptance racing with offer expiration at/past `expires_at` (`409`, offer `EXPIRED`, zero assignment).
      6. Four concurrent `READY` calls (single workflow & `ORDER_READY` outbox row) + two concurrent `DELIVERED` calls (single capacity decrement).
      7. Two expiration workers racing on the same expired offer (single `OFFER_EXPIRED` history & outbox event, single cascade to next rider).
  - Phase 1–4 regressions (`OpenApiAndSwaggerIT`, `ValidationAndErrorHandlingIT`, `FlywayFoundationIT`, `JpaPersistenceIT`, `Order*IT`, `Payment*IT`, `Rider*IT`, `AuthenticationIT`, `RoleAuthorizationIT`): all passed (`56/56` total ITs).

---

## 7. Live Docker Verification Results

Verified packaged `target/tomato-live-0.1.0-SNAPSHOT.jar` against containerized `postgres:16-alpine` and `redis:7-alpine` with `DISPATCH_OFFER_TIMEOUT_SECONDS=4`, `DISPATCH_EXPIRATION_CHECK_INTERVAL_MS=500`, `DISPATCH_OUTBOX_POLL_INTERVAL_MS=500`:
- `GET /actuator/health` -> `UP`; Flyway `V1`–`V5` applied; OpenAPI `/v3/api-docs` exposed all Phase 5 rider offer & admin dispatch routes.
- `POST /api/orders/{id}/status {"status":"READY"}` returned HTTP `200` in **99 ms** with `assigned_rider_id=null`.
- Async worker automatically offered to nearest Rider A (`attempt=1`), cascaded to Rider B (`attempt=2`) after `POST .../reject`, rejected Rider B's late `accept` after the 4-second timeout with **HTTP 409**, and cascaded to Rider C (`attempt=3`).
- Rider C accepted (`ACCEPTED`), progressed `READY -> PICKED_UP -> DELIVERED`, and returned to `AVAILABLE` with `assignedOrderCount=0`.
- `GET /api/admin/dispatch/orders/{orderId}` showed `workflow_status=ASSIGNED`, `offers=3`, `history=7`; Micrometer `/actuator/metrics` reported `offers.created=3.0`, `accepted=1.0`, `rejected=1.0`, `expired=1.0`.
- Secret leak scan across application logs recorded `0` matches.

---

## 8. Known Limitations & Phase 6 Readiness

- **Outbox & Exhausted Polling Interval:** Under heavy burst load, outbox recovery relies on `DISPATCH_OUTBOX_POLL_INTERVAL_MS=1000` (default) if an `@Async` fast-path event is missed; `EXHAUSTED` workflows retry on `DISPATCH_EXHAUSTED_RETRY_DELAY_SECONDS=30` up to `maxAttempts=10`. Wait-listed orders beyond `maxAttempts` require admin intervention or a future Phase 6 event trigger when a rider comes online.
- **No Real-Time Push / WebSockets Yet:** Riders currently poll `GET /api/riders/{id}/offers`; real-time WebSocket/SSE offer push, live tracking streams, and customer status updates belong to **Phase 6**.
- **Provisional Menu Pricing Preserved:** Trusted restaurant menu catalogue pricing remains deferred per Phase 2 boundaries.
- **Phase 6 Readiness:** Ready — `Order`, `DispatchWorkflow`, `DispatchOffer`, `DispatchHistory`, and `RiderLocationQueryService` emit clear state transitions and domain hooks ready for WebSocket/SSE notifications and real-time tracking in Phase 6.
