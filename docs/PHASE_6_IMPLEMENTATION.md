# Phase 6 Implementation Report — Real-Time Order Tracking, SSE & ETA Calculation

## 1. Summary

Phase 6 implemented real-time Server-Sent Events (SSE) order tracking at `GET /api/orders/{id}/track`, pre-stream authorization with cross-customer isolation, after-commit domain event streaming (`order_status`, `rider_assigned`, `rider_location`, `eta_update`, `order_delivered`, `order_cancelled`, `heartbeat`), stage-aware Haversine ETA calculation, `Last-Event-ID` snapshot recovery, bounded emitter lifecycle management with clean disconnect and `ContextClosedEvent` graceful shutdown handling, Micrometer tracking metrics, and updated API/architecture documentation.

All **72 unit tests** and **60 Testcontainers PostgreSQL 16 + Redis 7 integration tests** pass with zero failures, errors, or skips, and live Docker Compose HTTP SSE verification passed end-to-end.

---

## 2. Architecture & Data Flow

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

### Key Design Decisions
- **Spring MVC `SseEmitter`:** Consistent with the existing Servlet/JPA/Spring Security stack (avoids adding WebFlux unnecessarily).
- **Pre-Stream Authorization & JSON Error Responses:** `OrderTrackingAuthorizationService` allows owning `CUSTOMER`, owning `RESTAURANT`, and `ADMIN`; rejects `RIDER` with `403`, non-owners with non-disclosing `404`, and unauthenticated callers with `401`. `GlobalExceptionHandler` clears `PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE` and returns `application/json` even when `Accept: text/event-stream` is sent.
- **No Open DB Locks During Streaming:** `OrderTrackingService.openTrackingStream` reads committed order data in a brief read-only transaction and closes it before querying Redis GEO and flushing the `snapshot` event.
- **After-Commit Delivery:** `TrackingDomainEventListener` binds `OrderStatusChangedEvent` and `RiderAssignedEvent` to `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` + `@Async("trackingTaskExecutor")`, guaranteeing rolled-back transactions never leak SSE events.
- **Graceful Shutdown & Broken-Pipe Cleanup:** `InMemoryTrackingRouter` completes open emitters on `ContextClosedEvent` (prior to Tomcat's graceful shutdown phase) and `@PreDestroy`; `GlobalExceptionHandler` handles `AsyncRequestNotUsableException`, `AsyncRequestTimeoutException`, and committed-response `IOException` cleanly without error noise.
- **Single-Instance Broker Scope:** Current event routing uses `InMemoryTrackingRouter` / `InMemoryTrackingEventPublisher` behind `TrackingRouter` and `TrackingEventPublisher` interfaces. Multi-instance fan-out requires replacing the broker with Redis Pub/Sub and is **not** claimed in Phase 6.

---

## 3. Endpoint, Events & ETA Rules

### Endpoint & Authentication
- `GET /api/orders/{id}/track` (`Accept: text/event-stream`, `Authorization: Bearer <JWT>`, optional `Last-Event-ID`).
- Standard browser `EventSource` cannot send custom `Authorization` headers; use a `fetch()` streaming reader (`ReadableStream`) rather than passing long-lived JWTs in URL query strings (example in `README.md`).

### SSE Event Types
| Event | Payload Summary | Notes |
|---|---|---|
| `snapshot` | `event_id`, `sequence`, `order_id`, `order_status`, `rider`, `eta`, `recovery_mode: "LATEST_SNAPSHOT"`, `timestamp` | Initial committed state; terminal orders close immediately after delivery. |
| `order_status` | `event_id`, `sequence`, `order_id`, `status`, `reason`, `timestamp` | Emitted after commit; duplicate consecutive statuses suppressed. |
| `rider_assigned` | `event_id`, `sequence`, `order_id`, `rider_id`, `assigned_at`, `eta`, `timestamp` | Followed by `rider_location` (if fresh) and `eta_update`. |
| `rider_location` | `event_id`, `sequence`, `order_id`, `rider_id`, `lat`, `lng`, `location_updated_at` | Routed per active assigned `READY`/`PICKED_UP` order only (no cross-customer leakage). |
| `eta_update` | `event_id`, `sequence`, `order_id`, `eta_minutes`, `available`, `distance_km`, `is_estimate`, `calculated_at`, `reason` | Recalculated on assignment, `PICKED_UP`, and live GPS pings. |
| `order_delivered` / `order_cancelled` | Same schema as `order_status` | Terminal events followed by clean SSE completion. |
| `heartbeat` | `timestamp` | Periodic keep-alive (`TRACKING_SSE_HEARTBEAT_INTERVAL_MS=15000`). |

### Haversine ETA Algorithm (`EtaCalculationService`)
- Defaults: `average-speed-kmh=25`, `pickup-buffer-minutes=3`, `minimum-speed-kmh=5`.
- Before pickup (`PLACED`/`ACCEPTED`/`READY` with assigned rider): `distance = Haversine(rider, restaurant) + Haversine(restaurant, delivery)`, `minutes = ceil((distance / effectiveSpeed) * 60 + pickupBuffer)`.
- After pickup (`PICKED_UP`): `distance = Haversine(rider, delivery)`, `minutes = distance < 0.01 ? 0 : max(1, ceil((distance / effectiveSpeed) * 60))`.
- Unassigned, terminal, stale/offline rider location, missing coordinates, or invalid speed configs return `available: false` (`minutes: null`) with an explicit `reason`.

### Reconnection
- Reconnecting clients send `Last-Event-ID: <orderId>:<seq>`. Tomato Live performs **snapshot-based recovery** (`recovery_mode: "LATEST_SNAPSHOT"`) with `sequence > max(currentSeq, lastClientSeq)` rather than replaying historical events, preventing stale client state regression.

---

## 4. Observability

Added `TrackingMetrics` (`tomato.tracking.sse.connections.active` gauge, `opened`, `closed`, `events.published`, `delivery.failures`, `location.events`, `eta.failures`, `auth.failures`, `subscribers.cleaned`). No JWTs, phone numbers, or delivery addresses are logged.

---

## 5. Automated Test Results

Final `.\mvnw.cmd -B clean verify` run against PostgreSQL 16 and Redis 7 Testcontainers:
- **Unit tests (Surefire):** **72 / 72 passed** (`0` failures, `0` errors, `0` skips)
  - New Phase 6 unit tests: `OrderTrackingAuthorizationServiceTest` (`1`), `InMemoryTrackingRouterTest` (`1`), `EtaCalculationServiceTest` (`3`), `InMemoryTrackingEventPublisherTest` (`2`).
- **Integration tests (Failsafe):** **60 / 60 passed** (`0` failures, `0` errors, `0` skips)
  - New Phase 6 ITs:
    - `OrderTrackingSseFoundationIT` (`1`): pre-stream `401`/`403`/`404` with `Accept: text/event-stream`, admin/restaurant/customer `200 text/event-stream` initial snapshots with live Redis GEO coordinates (geohash tolerance verified).
    - `OrderTrackingLifecycleAndReconnectIT` (`2`): live end-to-end streaming across `PLACED -> ACCEPTED -> READY -> rider_assigned -> rider_location -> eta_update -> PICKED_UP -> DELIVERED`, sibling disconnect resilience, `Last-Event-ID` reconnect snapshot recovery (`sequence > lastEventId`), and `CANCELLED` terminal event completion.
    - `OrderTrackingEventIsolationIT` (`1`): rolled-back transaction emits zero SSE events; shared rider assigned two orders (`PICKED_UP` and `READY`) routes isolated order-specific locations and distinct ETAs to Customer A vs Customer B with zero cross-customer leakage.
  - All Phase 1–5 regression suites passed unchanged (`OpenApiAndSwaggerIT` now verifies `/api/orders/{id}/track`).

---

## 6. Live Docker Verification Results

Verified packaged `target/tomato-live-0.1.0-SNAPSHOT.jar` against containerized `postgres:16-alpine` and `redis:7-alpine` (`TRACKING_SSE_HEARTBEAT_INTERVAL_MS=3000`):
- `GET /actuator/health` -> `UP`.
- Pre-stream auth checks with `Accept: text/event-stream`: unauthenticated `401`, rider `403`, non-owning customer `404`.
- Live customer SSE stream received **16 events** ending with clean EOF: `snapshot` (`seq=1`, `PLACED`), `order_status` (`ACCEPTED`, `READY`), `rider_assigned` (`eta=22m`, `7.51 km`), `rider_location` + `eta_update` (`22m` -> `16m`, `5.25 km`), `PICKED_UP` (`13m` without buffer), `rider_location` + `eta_update` (`6m`, `2.36 km`), two live `heartbeat` frames, `order_status` (`DELIVERED`), and `order_delivered` (`seq=14`).
- Reconnect with `Last-Event-ID: <orderId>:99` returned `snapshot` (`sequence=100`, `order_status=DELIVERED`, `eta.available=false`).
- Micrometer `/actuator/metrics`: `opened=2.0`, `closed=2.0`, `active=0.0`, `published=15.0`, `locEvents=2.0`, `authFail=2.0`; secret leak scan logged `0` hits.

---

## 7. Known Limitations & Phase 7 Readiness

- **Single-Instance Event Router:** `InMemoryTrackingRouter` requires swapping with Redis Pub/Sub before horizontally scaling multiple API replicas.
- **Snapshot-Only Reconnection:** `Last-Event-ID` recovers from the latest committed snapshot rather than full historical event replay.
- **Phase 7 Readiness:** Ready — `OrderService`, `OrderStatusService`, `OrderStatusHistoryRepository`, `PaymentService`, `RiderLocationQueryService`, `EtaCalculationService`, and dispatch workflow/offer/history repositories provide clean read-only boundaries for Phase 7 AI support tooling and delay classification.
