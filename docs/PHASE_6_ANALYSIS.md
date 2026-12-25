# Phase 6 Analysis — Real-Time Order Tracking, SSE & ETA Calculation

## 1. Baseline Repository Inspection

Ran full baseline suite (`.\mvnw.cmd -B verify`) on `main` at commit `298bd30`:
- **Unit tests (Surefire):** **65 / 65 passed** (`0` failures, `0` errors, `0` skips)
- **Integration tests (Failsafe with PostgreSQL 16 + Redis 7 Testcontainers):** **56 / 56 passed** (`0` failures, `0` errors, `0` skips)

### Existing Components Reused
- **Order lifecycle & history (`com.tomato.order`):**
  - `OrderCreationTxService.createOrderAtomically` persists `Order` (`PLACED`), `OrderItem` snapshots, `OrderStatusHistory`, and `OrderIdempotency` inside `REQUIRES_NEW` transactions.
  - `OrderStatusService.transitionStatus` acquires `SELECT ... FOR UPDATE` row locks, validates `OrderStateMachine` transitions (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` and policy-controlled `CANCELLED`), records `OrderStatusHistory`, and notifies `OrderDispatchHook`.
  - `Order` holds `customer`, `restaurant` (including `latitude`, `longitude`), `assignedRider`, `assignedAt`, `deliveryLatitude`, and `deliveryLongitude`.
  - `V5__dispatch_engine.sql` already provides `idx_orders_assigned_rider_status ON orders(assigned_rider_id, status)`.
- **Rider location & Redis GEO (`com.tomato.rider`):**
  - `RiderLocationService.updateRiderLocation` executes a brief read-only auth/status transaction, closes it before calling `RedisRiderLocationStore.upsertLocation` (Lua script writing `tomato:riders:geo`, `tomato:riders:last_seen`, `tomato:riders:availability` atomically), and avoids PostgreSQL writes for steady-state pings.
  - `RiderLocationQueryService.getLatestLocation(riderId)` returns `Optional<RiderLocationSnapshot>` including coordinates, `lastSeenAt`, and real-time `stale` check (`maxAgeSeconds = 60`).
- **Dispatch assignment (`com.tomato.dispatch`):**
  - `RiderOfferService.acceptOffer` locks `orders -> dispatch_workflows -> dispatch_offers -> riders` in PostgreSQL, assigns `order.assignedRider` atomically, increments `assignedOrderCount`, and logs `DispatchHistory`.
- **Security & Error Envelope (`com.tomato.config`, `com.tomato.common`):**
  - Stateless JWT Bearer auth via `JwtAuthenticationFilter` + `RestAuthenticationEntryPoint` (`401`) + `RestAccessDeniedHandler` (`403`), wrapped in `ApiResponse<T>`.
  - Note: Adding `.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()` in `SecurityConfig` is required so Spring Security permits servlet container async completion/timeout dispatches after `SseEmitter` streams close without spurious `AccessDeniedException` on committed responses.
  - Pre-stream exceptions in `GlobalExceptionHandler` must also strip `HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE` and explicitly emit `application/json` so `Accept: text/event-stream` requests still receive standard JSON `403`/`404`/`503` responses when stream setup fails.

---

## 2. Tracking Architecture (`com.tomato.tracking`)

Using Spring MVC **`SseEmitter`** (matching the existing Spring Boot Web / Servlet stack cleanly — WebFlux is avoided because the existing codebase is blocking JPA + JDBC + Spring Security Servlet).

```text
Rider App
   |
   | Location ping
   v
Rider Location API
   |
   +------> Redis GEO
   |
   v
Tracking Event Publisher
   |
   v
Event Broker / Tracking Router
   |
   v
Order-specific SSE Subscribers
   |
   v
Customer App

Order Service
   |
   | Status / Assignment Events
   v
Event Publisher
   |
   v
Tracking Router
   |
   v
Customer SSE Stream

ETA Service
   |
   +------> Rider Location
   +------> Restaurant Coordinates
   +------> Customer Coordinates
   |
   v
Estimated Arrival Time
```

---

## 3. Event Sources & Commit Safety

| Trigger Source | Mechanism | Delivery Timing | Event(s) Emitted |
|---|---|---|---|
| `OrderCreationTxService.createOrderAtomically` | Spring `ApplicationEventPublisher` -> `@TransactionalEventListener(AFTER_COMMIT)` | Strictly after DB commit | `order_status` (`PLACED`) |
| `OrderStatusService.transitionStatus` | Spring `ApplicationEventPublisher` -> `@TransactionalEventListener(AFTER_COMMIT)` | Strictly after DB commit | `order_status`; plus `order_delivered` (`DELIVERED`) or `order_cancelled` (`CANCELLED`) + stream completion |
| `RiderOfferService.acceptOffer` | `ApplicationEventPublisher` inside `transactionTemplate` | Strictly after DB commit | `rider_assigned` + `eta_update` |
| `RiderLocationService.updateRiderLocation` | `RiderLocationUpdateHook` called only after Redis `upsertLocation` succeeds | Strictly after Redis write (never writes pings to PG) | Lookup rider's active `READY`/`PICKED_UP` orders via `idx_orders_assigned_rider_status`; per tracked order emit `rider_location` + recalculated `eta_update` |
| `SseHeartbeatScheduler` | `@Scheduled` interval (`tomato.tracking.sse.heartbeat-interval-ms=15000`) | Periodic | `heartbeat` on all open subscribers |

- Rolled-back PostgreSQL transactions or failed Redis writes never invoke downstream SSE delivery.
- Zero SQL schema migrations are required in Phase 6 (`V5` already indexes `orders(assigned_rider_id, status)` and stores restaurant and delivery coordinates).

---

## 4. ETA Calculation Strategy

Dedicated `EtaCalculationService` using explainable **Haversine distance** and configurable speed/buffers:
- Defaults: `tomato.tracking.eta.average-speed-kmh=25`, `pickup-buffer-minutes=3`, `minimum-speed-kmh=5`.
- **Stage rules:**
  - Unassigned (`assignedRider == null`) -> ETA unavailable (`available=false`, `minutes=null`).
  - Terminal (`DELIVERED`, `CANCELLED`) -> ETA unavailable (`available=false`, `reason="Order is already in terminal state"`).
  - Stale/offline or missing rider coordinates -> ETA unavailable (`available=false`, `reason="Live rider location is unavailable or stale"`).
  - Before pickup (`PLACED`, `ACCEPTED`, `READY` with assigned rider):
    `distance_km = Haversine(rider, restaurant) + Haversine(restaurant, delivery)`
    `eta_minutes = ceil((distance_km / effective_speed_kmh) * 60) + pickup_buffer_minutes`.
  - After pickup (`PICKED_UP`):
    `distance_km = Haversine(rider, delivery)`
    `eta_minutes = ceil((distance_km / effective_speed_kmh) * 60)`.
  - Negative or NaN outputs are prevented; `is_estimate` is always `true` when available.

---

## 5. Authorization, Isolation & Connection Lifecycle

- **Endpoint:** `GET /api/orders/{id}/track` (`text/event-stream`).
- **Authentication:** `Authorization: Bearer <JWT>` (no JWT query parameter workaround; frontend uses `fetch`-based streaming client).
- **Authorization:**
  - `ADMIN`: allowed on any order.
  - `CUSTOMER`: owning customer only (non-owners receive non-disclosing `404`).
  - `RESTAURANT`: owning restaurant only (non-owners receive non-disclosing `404`).
  - `RIDER`: denied (`403 FORBIDDEN`).
- **Multi-order rider isolation:** A rider's ping fans out separately per active assigned order; each `rider_location` and `eta_update` payload carries only that single `order_id` and its own ETA, preventing cross-customer data exposure.
- **SSE Bounds & Cleanup:** `InMemoryTrackingRouter` bounds connections per order (`max-connections-per-order=20`) and globally (`max-total-connections=5000`), removes subscribers immediately in `onCompletion`, `onTimeout`, `onError`, and send-failure paths, and completes open emitters cleanly on `@PreDestroy` shutdown.
- **Reconnection & Single-Instance Scope:** Reconnects via `Last-Event-ID` recover using the latest authoritative **initial snapshot** (`sequence > lastEventId`) rather than historical event replay, avoiding false replay guarantees. Because active `SseEmitter` routing uses an in-memory broker behind `TrackingEventPublisher` / `TrackingRouter`, Phase 6 targets single-instance deployment (multi-instance delivery requires replacing the router with Redis Pub/Sub).

---

## 6. Testing Strategy

1. **Unit tests:** Haversine accuracy, ETA pre-pickup vs post-pickup, missing/stale rider coords, invalid speed config, auth failures, sequence monotonicity, DTO JSON serialization, bounded subscriber limits/cleanup.
2. **SSE & Authorization ITs (PostgreSQL + Redis Testcontainers):** real `HttpClient` streaming + MockMvc tests for `200 text/event-stream` snapshot, `401`/`403`/`404` JSON errors, live status transitions, assignment event, live rider pings pushing `rider_location` + `eta_update`, `Last-Event-ID` reconnect, and subscriber disconnect cleanup.
3. **Isolation & Transaction Safety ITs:** rolled-back tx emits zero SSE events, multi-order rider routes distinct order coordinates/ETAs to Customer A vs Customer B with zero cross-leakage, disconnect of one subscriber leaves sibling intact.
4. **Regression:** Full Phase 1–5 suite (`65` unit + `56` ITs) continues passing unchanged.
