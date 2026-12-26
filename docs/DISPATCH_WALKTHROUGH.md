# Tomato Live — Dispatch Walkthrough Notes (`docs/DISPATCH_WALKTHROUGH.md`)

Concise, source-backed answers for technical evaluation walkthroughs.

---

## 1. How Double Assignment Is Prevented

Defense-in-depth across PostgreSQL locks and partial unique indexes (zero distributed Java `synchronized` locks):
- **Global pessimistic lock order:** Both offer creation and offer acceptance lock rows strictly in order `orders -> dispatch_workflows -> dispatch_offers -> riders` (`DispatchWorkerService.java:235`, `RiderOfferService.java:164,225`).
- **Atomic checks under lock:** `RiderOfferService.java:240-269` verifies offer is `PENDING` and unexpired, `order.status == READY`, `order.assigned_rider_id == null`, workflow not `ASSIGNED`/`CANCELLED`, payment `PAID`, and rider capacity available.
- **Database hard constraints (`V5__dispatch_engine.sql`):**
  - `uq_dispatch_workflows_order` (line `27`) — one workflow per order.
  - `uq_dispatch_offers_one_pending_per_order` (line `59`) — at most one active `PENDING` offer per order.
  - `uq_dispatch_offers_one_accepted_per_order` (line `63`) — at most one `ACCEPTED` offer per order.
  - `uq_dispatch_outbox_dedupe_key` (line `86`) — prevents duplicate `ORDER_READY:{orderId}` outbox events.
- **Verified by:** `DispatchConcurrencyIT` (7 multi-threaded scenarios) + Phase 10/11 live PostgreSQL invariant checks (`duplicate_accepted_offers = 0`, `duplicate_pending_offers = 0`).

---

## 2. What Happens When a Rider Accepts After the 30-Second Timeout

Even if the background expiration sweep (`DispatchExpirationScheduler`) has **not** run yet, acceptance strictly enforces server-side UTC expiration inside the locked transaction:
- `RiderOfferService.validatePendingNotExpired` (`RiderOfferService.java:177,240,325`) checks `offer.getStatus() == EXPIRED` or `!now.isBefore(offer.getExpiresAt())` using server `Clock` and throws `DispatchConflictException(ErrorCode.OFFER_EXPIRED, ...)` -> **HTTP `409 Conflict`**.
- Meanwhile, `DispatchExpirationService` (`expireDueOffers` / `expireSingleOffer`) locks `orders -> dispatch_workflows -> dispatch_offers`, marks the offer `EXPIRED`, appends `OFFER_EXPIRED` history, and enqueues an outbox event `OFFER_EXPIRED:{offerId}` to cascade to the next nearest eligible rider excluding prior attempts.
- **Verified by:** `RiderOfferLifecycleIT`, `DispatchConcurrencyIT`, and Phase 10/11 simulator runs (actual `409 OFFER_EXPIRED` rejections and automatic cascade).

---

## 3. How Rider Location Writes Scale

Steady-state 5-second GPS pings (`100` riders = `20 pings/sec`, `1.728M/day`) avoid PostgreSQL write amplification:
- `RiderLocationService.updateRiderLocation` (`RiderLocationService.java:53-74`) runs a brief read-only transaction (`status.setRollbackOnly()`) to verify ownership/status, closes the DB connection **before** Redis I/O, executes an atomic Lua script (`RedisRiderLocationStore.java:41-44,85`), and writes to PostgreSQL **only** when availability state actually changes (`authorized.previousStatus() != targetStatus`, line `72`).
- Single-RTT Lua script (`UPSERT_LOCATION_SCRIPT`) updates all 3 keys atomically: `GEOADD tomato:riders:geo` + `ZADD tomato:riders:last_seen` (server UTC `epochMillis`) + `HSET tomato:riders:availability`.
- Candidate discovery uses Redis 7 `GEOSEARCH`, never scanning PostgreSQL `riders`. Redis failures return `503 SERVICE_UNAVAILABLE` rather than silently falling back to stale relational coordinates.

---

## 4. How Rider Capacity Is Enforced Under Concurrency

Redis is used **only** for spatial discovery; PostgreSQL is the source of truth for capacity:
- `RiderOfferService.java:225,266-274` acquires a `PESSIMISTIC_WRITE` row lock (`SELECT ... FOR UPDATE`) on the `riders` row inside the acceptance transaction, checks `rider.hasRemainingCapacity()` (`assignedOrderCount < capacity`), increments `assignedOrderCount`, and flips `availabilityStatus` to `BUSY` when full.
- Database hard constraints (`V4__rider_management_extensions.sql:10-11`):
  - `chk_riders_assigned_count_non_negative CHECK (assigned_order_count >= 0)`
  - `chk_riders_assigned_lte_capacity CHECK (assigned_order_count <= capacity)`
- **Exactly-once capacity release:** `DefaultOrderDispatchHook.java:62-67` locks the rider row and guards decrement behind `orders.capacity_released = false`, flipping it to `true` atomically on `DELIVERED` or post-assignment `CANCELLED`.
- **Verified by:** `DispatchConcurrencyIT` (two `READY` orders racing for final capacity slot -> `200` + `409`; concurrent `DELIVERED` -> single decrement) + live simulator PG checks (`capacity_violations = 0`, `unreleased_delivered_orders = 0`).

---

## 5. How Asynchronous Dispatch Is Separated From HTTP Requests

Transactional outbox + post-commit `@Async` wakeup + `FOR UPDATE SKIP LOCKED` recovery poller:
- Inside `POST /api/orders/{id}/status` (`READY`), `DispatchWorkflowService.enqueueOrderReadyDispatch` (`DispatchWorkflowService.java:65,96-103`) writes `dispatch_workflows` and `dispatch_outbox_events` (`ORDER_READY:{orderId}`) in the **same** PostgreSQL ACID transaction as the `READY` transition and returns HTTP `200` immediately without calling Redis GEO.
- `DispatchOutboxListener` (`@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` + `@Async("dispatchTaskExecutor")`) immediately triggers `DispatchWorkerService.processOutboxEvent` after commit.
- If the JVM crashes between commit and async execution, `DispatchWorkerScheduler` polls claimable rows via PostgreSQL `FOR UPDATE SKIP LOCKED` (`DispatchWorkerService.java:171`) and reclaims expired `PROCESSING` leases.
- `DispatchWorkerService.java:146-148` runs Redis `GEOSEARCH` **completely outside** database transactions and row locks before acquiring short write locks to emit a 30-second offer.
- **Residual note (`F-05`):** Fallback candidate rider locks in `DispatchWorkerService.java:276` follow distance order rather than sorted UUID order; PostgreSQL deadlock detection + outbox retry keeps correctness safe.
