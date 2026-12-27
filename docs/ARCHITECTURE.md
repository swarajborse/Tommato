# Tomato Live — Architecture Documentation

## 1. Modular Monolith Overview

Tomato Live is architected as a **package-by-feature modular monolith** targeting 50,000 daily orders, 100+ concurrent riders, and 300 simultaneous dispatch requests in a single city.

Domain modules (`user`, `customer`, `restaurant`, `rider`, `admin`, `order`, `payment`, `dispatch`, `tracking`, `support`, `eval`) remain isolated behind explicit package boundaries and interfaces (`OrderPaymentEligibilityChecker` for payments; `OrderDispatchHook` between `order` and `dispatch`; `RiderLocationQueryService`, `RiderLocationStore`, and `RiderDispatchEligibilityService` between `dispatch` and `rider`; Spring domain events + `TrackingRouter` / `TrackingEventPublisher` / `TrackingEtaCalculator` for Phase 6 live tracking; read-only service-backed tools via `OrderService`, `DispatchQueryService`, `RiderLocationQueryService`, and `TrackingEtaCalculator` for Phase 7 AI support; and feature-flagged `EvalController` / `EvalActorService` in `eval` for Phase 8 bootstrap).

### Final Logical Flow

```text
                    Customer / Restaurant / Rider
                                |
                                v
                         Spring Boot API
                                |
              +-----------------+-----------------+
              |                 |                 |
              v                 v                 v
          Order Module      Rider Module      Support Module
              |                 |                 |
              v                 v                 v
          PostgreSQL        Redis GEO          AI Tools
              |                 |
              v                 v
        Transactional       Location
           Outbox           Ingestion
              |
              v
       Async Dispatch Worker
              |
              v
        Rider Offers
              |
              v
      Atomic Assignment
              |
              v
       Tracking Events
              |
              v
           SSE
              |
              v
           Customer
```

---

## 1C. AI Support Agent & Delay Analysis Architecture (Phase 7)

```text
Customer
   |
   | POST /api/support/ask
   v
Support Controller
   |
   v
Authentication + Order Ownership Check
   |
   v
Intent Classifier
   |
   v
Support Agent
   |
   +----> Order Lookup
   |
   +----> Order Timeline
   |
   +----> Rider Location
   |
   +----> ETA Service
   |
   +----> Dispatch History
   |
   v
Grounded Context
   |
   v
LLM / Deterministic Fallback
   |
   v
Customer Response


Admin
   |
   | GET /api/admin/orders/{id}/delay-analysis
   v
Delay Analysis Service
   |
   +----> Order Timeline
   +----> Dispatch History
   +----> Rider Location
   |
   v
Evidence-based Delay Classification
```

---

## 1B. Real-Time Order Tracking & ETA Architecture (Phase 6)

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

## 1A. Asynchronous Dispatch Engine Sequence (Phase 5)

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

---

## 2. Rider Location & Offline Detection Flow (Phase 4)

```text
Rider Mobile App
       |
       | POST /api/riders/{id}/location
       v
Rider Location Controller
       |
       v
Rider Location Service
       |
       +------> Rider Repository (PostgreSQL)
       |
       +------> Redis GEO Index
       |             |
       |             +---- Latest Coordinates
       |             +---- Heartbeat Timestamp
       |
       v
Location Response

Background Offline Monitor
       |
       v
Redis Heartbeat Index
       |
       v
Mark Stale Riders OFFLINE
       |
       v
Nearby Search Excludes Offline Riders
```

### Redis Key Structure

| Key | Redis Structure | Member / Field | Score / Value | Purpose |
|---|---|---|---|---|
| `tomato:riders:geo` | `GEO` (`ZSET`) | `<riderId>` | `(lng, lat)` Web Mercator geohash | `GEOADD` / `GEOSEARCH` spatial queries |
| `tomato:riders:last_seen` | `ZSET` | `<riderId>` | Server receive `epochMillis` | O(log N) expiry sweeps via `ZRANGEBYSCORE` |
| `tomato:riders:availability` | `HASH` | `<riderId>` | `AVAILABLE \| BUSY \| OFFLINE` | Fast status filtering paired with fresh heartbeats |

---

## 3. Component Diagram (Phases 1–7 Implemented)

```mermaid
flowchart TB
    Client["Web / Mobile / Swagger UI (/docs)"] --> SecurityFilter["JwtAuthenticationFilter + SecurityConfig"]
    Gateway["Payment Provider Webhook"] --> WebhookCtrl["PaymentWebhookController (POST /api/payments/webhook)"]
    SecurityFilter --> AuthCtrl["AuthController (/api/auth/*)"]
    SecurityFilter --> UserCtrl["UserController (/api/users/me)"]
    SecurityFilter --> CustomerCtrl["CustomerController (/api/customers/me)"]
    SecurityFilter --> RestaurantCtrl["RestaurantController (/api/restaurants/me)"]
    SecurityFilter --> RiderCtrl["RiderController (/api/riders/me*)"]
    SecurityFilter --> RiderLocCtrl["RiderLocationController (POST /api/riders/{id}/location)"]
    SecurityFilter --> OfferCtrl["RiderOfferController (/api/riders/{id}/offers*)"]
    SecurityFilter --> AdminCtrl["AdminController + AdminRiderController + AdminDispatchController (/api/admin/*)"]
    SecurityFilter --> OrderCtrl["OrderController (/api/orders/*)"]
    SecurityFilter --> TrackCtrl["OrderTrackingController (GET /api/orders/{id}/track SSE)"]
    SecurityFilter --> PayCtrl["PaymentController (/api/payments/*)"]

    OrderCtrl --> OrderSvc["OrderService + OrderStatusService"]
    OrderSvc --> PaymentPort["OrderPaymentEligibilityChecker"]
    PaymentPort <|.. EligibilityImpl["DatabaseOrderPaymentEligibilityChecker"]
    OrderSvc --> DispatchPort["OrderDispatchHook"]
    DispatchPort <|.. DispatchHookImpl["DefaultOrderDispatchHook"]

    PayCtrl --> PaymentSvc["PaymentService (MockPaymentProvider)"]
    WebhookCtrl --> WebhookSvc["PaymentWebhookService (Raw-Body HMAC-SHA256)"]

    RiderLocCtrl --> RiderLocSvc["RiderLocationService"]
    RiderLocSvc --> LocStore["RedisRiderLocationStore (Atomic Lua)"]
    DispatchHookImpl --> WorkflowSvc["DispatchWorkflowService (Transactional Outbox)"]
    OutboxListener["DispatchOutboxListener (@Async AFTER_COMMIT)"] --> WorkerSvc["DispatchWorkerService"]
    WorkerScheduler["DispatchWorkerScheduler (SKIP LOCKED)"] --> WorkerSvc
    ExpScheduler["DispatchExpirationScheduler"] --> ExpSvc["DispatchExpirationService"]
    ExpSvc --> WorkerSvc
    WorkerSvc --> LocQuery["RedisRiderLocationQueryService (GEOSEARCH)"]
    OfferCtrl --> OfferSvc["RiderOfferService"]
    Monitor["RiderOfflineMonitor (@Scheduled)"] --> OfflineSvc["RiderOfflineDetectionService"]
    OfflineSvc --> LocStore

    TrackCtrl --> TrackSvc["OrderTrackingService"]
    TrackSvc --> TrackAuth["OrderTrackingAuthorizationService"]
    TrackSvc --> EtaSvc["EtaCalculationService (Haversine)"]
    TrackSvc --> TrackRouter["InMemoryTrackingRouter (Bounded SseEmitter)"]
    TrackListener["TrackingDomainEventListener (@Async AFTER_COMMIT)"] --> TrackPub["InMemoryTrackingEventPublisher"]
    TrackPub --> TrackRouter
    TrackPub --> EtaSvc
    HeartbeatSched["SseHeartbeatScheduler (@Scheduled)"] --> TrackRouter

    OrderSvc --> Postgres[("PostgreSQL 16 (Flyway V1-V5)")]
    PaymentSvc --> Postgres
    WebhookSvc --> Postgres
    RiderLocSvc --> Postgres
    WorkflowSvc --> Postgres
    WorkerSvc --> Postgres
    OfferSvc --> Postgres
    ExpSvc --> Postgres
    OfflineSvc --> Postgres
    TrackSvc --> Postgres
    LocStore --> Redis[("Redis 7 (GEO / ZSET / HASH)")]
```

---

## 4. Database ER Diagram (`V1`–`V5__dispatch_engine.sql`)

```mermaid
erDiagram
    USERS {
        uuid id PK
        varchar name
        varchar email UK
        varchar password_hash
        varchar role
        varchar phone
        boolean active
        timestamptz created_at
        timestamptz updated_at
    }

    CUSTOMERS {
        uuid id PK
        uuid user_id UK,FK
        timestamptz created_at
    }

    RESTAURANTS {
        uuid id PK
        uuid user_id UK,FK
        varchar name
        text address
        double latitude
        double longitude
        boolean active
        timestamptz created_at
    }

    RIDERS {
        uuid id PK
        uuid user_id UK,FK
        integer capacity
        integer assigned_order_count
        varchar availability_status
        boolean operationally_available
        timestamptz last_seen_at
        boolean active
        timestamptz created_at
        timestamptz updated_at
    }

    ORDERS {
        uuid id PK
        uuid customer_id FK
        uuid restaurant_id FK
        uuid assigned_rider_id FK
        varchar status
        numeric total
        varchar currency
        text delivery_address
        double delivery_latitude
        double delivery_longitude
        varchar idempotency_key
        timestamptz assigned_at
        boolean capacity_released
        timestamptz created_at
        timestamptz updated_at
    }

    ORDER_ITEMS {
        uuid id PK
        uuid order_id FK
        varchar item_name
        integer quantity
        numeric unit_price
        numeric subtotal
    }

    ORDER_STATUS_HISTORY {
        uuid id PK
        uuid order_id FK
        varchar previous_status
        varchar new_status
        uuid changed_by FK
        varchar reason
        timestamptz created_at
    }

    ORDER_IDEMPOTENCY {
        uuid id PK
        uuid customer_id FK
        varchar idempotency_key
        varchar request_hash
        uuid order_id FK
        integer response_status
        timestamptz created_at
    }

    PAYMENTS {
        uuid id PK
        uuid order_id FK
        varchar provider
        varchar provider_payment_id UK
        numeric amount
        varchar currency
        varchar status
        timestamptz created_at
        timestamptz updated_at
        timestamptz paid_at
    }

    PAYMENT_WEBHOOK_EVENTS {
        uuid id PK
        varchar provider_event_id UK
        varchar event_type
        varchar payload_hash
        varchar processing_status
        timestamptz received_at
        timestamptz processed_at
        varchar failure_reason
    }

    PAYMENT_WEBHOOK_ATTEMPTS {
        uuid id PK
        varchar provider_event_id
        varchar event_type
        varchar payload_hash
        varchar outcome
        varchar details
        timestamptz created_at
    }

    DISPATCH_WORKFLOWS {
        uuid id PK
        uuid order_id UK,FK
        varchar status
        integer current_attempt
        integer max_attempts
        uuid assigned_rider_id FK
        timestamptz round_started_at
        timestamptz next_retry_at
        varchar last_failure_reason
        timestamptz created_at
        timestamptz updated_at
    }

    DISPATCH_OFFERS {
        uuid id PK
        uuid workflow_id FK
        uuid order_id FK
        uuid rider_id FK
        varchar status
        integer attempt_number
        timestamptz created_at
        timestamptz expires_at
        timestamptz responded_at
    }

    DISPATCH_OUTBOX_EVENTS {
        uuid id PK
        uuid order_id FK
        varchar event_type
        varchar dedupe_key UK
        varchar status
        integer retry_count
        timestamptz next_attempt_at
        timestamptz locked_until
        varchar last_error
        timestamptz created_at
        timestamptz processed_at
    }

    DISPATCH_HISTORY {
        uuid id PK
        uuid workflow_id FK
        uuid order_id FK
        uuid offer_id
        uuid rider_id
        varchar event_type
        varchar details
        timestamptz created_at
    }

    USERS ||--o| CUSTOMERS : "has profile"
    USERS ||--o| RESTAURANTS : "owns profile"
    USERS ||--o| RIDERS : "operates as"
    CUSTOMERS ||--o{ ORDERS : "places"
    RESTAURANTS ||--o{ ORDERS : "receives"
    RIDERS ||--o{ ORDERS : "assigned to"
    ORDERS ||--|{ ORDER_ITEMS : "contains snapshot"
    ORDERS ||--o{ ORDER_STATUS_HISTORY : "records audit"
    USERS ||--o{ ORDER_STATUS_HISTORY : "changed by"
    CUSTOMERS ||--o{ ORDER_IDEMPOTENCY : "scopes key"
    ORDERS ||--o{ ORDER_IDEMPOTENCY : "binds result"
    ORDERS ||--o{ PAYMENTS : "settles via"
    ORDERS ||--o| DISPATCH_WORKFLOWS : "tracks dispatch"
    DISPATCH_WORKFLOWS ||--o{ DISPATCH_OFFERS : "emits"
    RIDERS ||--o{ DISPATCH_OFFERS : "receives"
    ORDERS ||--o{ DISPATCH_OUTBOX_EVENTS : "enqueues"
    DISPATCH_WORKFLOWS ||--o{ DISPATCH_HISTORY : "audits"
```

---

## 5. Order State Machine & Cancellation Policy

```mermaid
stateDiagram-v2
    [*] --> PLACED: POST /api/orders (CUSTOMER)
    PLACED --> ACCEPTED: RESTAURANT / ADMIN (requires Payment PAID)
    PLACED --> CANCELLED: CUSTOMER / ADMIN
    ACCEPTED --> READY: RESTAURANT / ADMIN
    ACCEPTED --> CANCELLED: CUSTOMER (policy) / ADMIN
    READY --> PICKED_UP: Assigned RIDER (or ADMIN with assigned rider)
    READY --> CANCELLED: ADMIN before/during dispatch (cancels workflow + releases slot)
    PICKED_UP --> DELIVERED: Assigned RIDER (releases rider capacity once)
    DELIVERED --> [*]
    CANCELLED --> [*]
```

---

## 6. Transaction, Concurrency & Redis Strategy

1. **Asynchronous Dispatch & Outbox Delivery (`DispatchWorkflowService` + `DispatchWorkerService`):**
   - `OrderStatusService` transitions to `READY` and inserts `dispatch_workflows` + `dispatch_outbox_events` (`ORDER_READY:{orderId}`) in the **same PostgreSQL ACID transaction**.
   - `@TransactionalEventListener(AFTER_COMMIT)` triggers `@Async("dispatchTaskExecutor")` immediately without holding HTTP threads; a `@Scheduled` `FOR UPDATE SKIP LOCKED` poller recovers any missed or crashed events.
   - `DispatchWorkerService` never holds PostgreSQL row locks while calling Redis `GEOSEARCH`: Step 1 performs a short read-only precheck; Redis discovery executes outside any transaction; Step 2 locks in global order **`orders -> dispatch_workflows -> dispatch_offers -> riders`** and re-validates eligibility before creating a 30-second `PENDING` offer.
2. **Offer Acceptance, Expiration & Capacity Safety (`RiderOfferService` + `DispatchExpirationService`):**
   - PostgreSQL enforces partial unique constraints (`uq_dispatch_offers_one_pending_per_order`, `uq_dispatch_offers_one_accepted_per_order`) plus `CHECK (assigned_order_count <= capacity)`.
   - `RiderOfferService.acceptOffer` checks Redis online freshness first, then acquires row locks in `orders -> dispatch_workflows -> dispatch_offers -> riders` order, validates `now < expires_at`, `READY`, `assigned_rider_id IS NULL`, `PAID`, and capacity, and updates order assignment + rider count + workflow status + `DispatchHistory` atomically.
   - `DispatchExpirationService` expires timed-out offers (`EXPIRED`) and enqueues `OFFER_EXPIRED:{offerId}` outbox events to cascade to the next nearest eligible rider; late acceptance returns `409 OFFER_EXPIRED` even before background expiration runs.
   - `DefaultOrderDispatchHook.onOrderDelivered` (and `onOrderCancelled`) decrements `assigned_order_count` guarded by `orders.capacity_released = false` so duplicate requests never over-release capacity.
3. **High-Frequency Rider Telemetry (`RiderLocationService` + `RedisRiderLocationStore`):**
   - `RiderLocationService.updateRiderLocation` executes a brief read-only PostgreSQL transaction to verify ownership and durable state, releases the DB connection before Redis I/O, and executes an atomic Lua script updating `tomato:riders:geo`, `tomato:riders:last_seen`, and `tomato:riders:availability` in one round-trip.
   - PostgreSQL `riders.availability_status` is updated only when status transitions (e.g. `OFFLINE -> AVAILABLE`) using compare-and-set style guards so steady-state 5-second pings trigger zero PostgreSQL writes.
   - If Redis is unreachable, `RedisRiderLocationStore` throws `ServiceUnavailableException` (`503 SERVICE_UNAVAILABLE`) without falling back to stale relational coordinates.
2. **Offline Detection (`RiderOfflineDetectionService`):**
   - Runs periodically using injectable `Clock` (`systemUtcClock` in prod) and an atomic Lua sweep over `ZRANGEBYSCORE tomato:riders:last_seen -inf cutoffEpochMs`, removing stale members from both `last_seen` and `geo`, marking Redis availability `OFFLINE`, and executing one batch PG `UPDATE` only when expired riders are found.
   - Even before the sweep runs, `RedisRiderLocationQueryService` and `DefaultRiderDispatchEligibilityService` reject expired heartbeats in real time.
4. **Real-Time SSE Tracking & Transaction Isolation (Phase 6):**
   - `OrderTrackingService.openTrackingStream` reads the committed order snapshot inside a brief read-only transaction and closes it BEFORE opening or flushing `SseEmitter` network I/O.
   - `TrackingDomainEventListener` uses `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` + `@Async("trackingTaskExecutor")` for `OrderStatusChangedEvent` and `RiderAssignedEvent`, guaranteeing rolled-back transactions never leak events to SSE clients.
   - `RiderLocationUpdatedEvent` fires only after atomic Redis GEO persistence succeeds; `InMemoryTrackingEventPublisher` reads `findByAssignedRiderIdAndStatusIn` (`READY`, `PICKED_UP` via `idx_orders_assigned_rider_status`) only when active subscribers exist and routes isolated per-order `rider_location` and recalculated Haversine `eta_update` payloads.
   - `InMemoryTrackingRouter` caps per-order and total `SseEmitter` instances (`20` / `5000`), synchronizes writes per session, ignores duplicate statuses, increments monotonic per-order sequences (`Last-Event-ID` snapshot recovery), and completes all open emitters on `ContextClosedEvent` / `@PreDestroy` prior to Tomcat graceful shutdown.
   - **Single-Instance Scope:** Cross-instance SSE delivery requires swapping `InMemoryTrackingRouter` / `InMemoryTrackingEventPublisher` with a Redis Pub/Sub broker and is not claimed in Phase 6.
5. **Order Idempotency, Status Locking & Payment Webhook Durability (Phases 2–3 Preserved):**
   - `REQUIRES_NEW` transaction boundaries, `SELECT ... FOR UPDATE` row locks (orders locked before payments), partial unique `uq_payments_order_succeeded`, and raw-body HMAC-SHA256 verification remain intact.
6. **Bonus Features — Order Batching, Surge-Aware Assignment & Distributed Rate Limiting:**
   - **Order Batching (`OrderBatchCompatibilityEvaluator` + `EtaCalculationService`):** Enforces a hard maximum of `2` active orders per rider (regardless of higher `riders.capacity`), pickup distance `<= 1.5 km`, and delivery distance `<= 3.0 km`. Re-evaluated atomically under the already-held `riders` row lock during both offer creation (checking assigned `READY`/`PICKED_UP` orders and live `PENDING` offers) and offer acceptance (checking other assigned orders) with zero cross-order row locks. Batch-aware ETA picks up `READY` orders in `(assignedAt, orderId)` order (pickup buffer once per distinct restaurant `> 50 m` apart) and delivers greedily nearest-next up to the target order across SSE snapshots/events and AI support `EtaTool`.
   - **Surge-Aware Assignment (`SurgeAssignmentStrategy`):** Disabled by default (`DISPATCH_SURGE_ENABLED=false`). When enabled and local unassigned `READY` orders / fresh `AVAILABLE` riders `>= 1.5` (or supply is `0` with demand `> 0`), expands `GEOSEARCH` radius up to `1.5×` and ranks candidates by `distanceKm + assignedOrderCount * 0.75`. Runs strictly outside DB transactions/locks, falls back cleanly to baseline nearest-distance ordering on error, and never modifies customer prices or order totals.
   - **Distributed Rate Limiting (`RedisRateLimiter` + `RateLimitInterceptor` + `ClientIpResolver`):** Atomic Redis Lua fixed-window script (`INCR`, `EXPIRE`, `TTL < 0` guard) protects `login`, `register`, `orders`, `rider location`, `payment webhook`, `support`, and `eval` (skipped when `EVAL_ENABLED=false` so HTTP `404` is preserved). All policies fail open on Redis outage (`support_ask` falls back to in-memory `SupportRateLimiter`), emit `Retry-After` / `X-RateLimit-Limit` / `X-RateLimit-Remaining` (exposed via CORS), and ignore `X-Forwarded-For` unless `RATE_LIMIT_TRUST_FORWARDED_HEADERS=true`.

---

## 7. Known Limitations & Deferred Future Work

The following capabilities remain deferred outside the current single-instance modular monolith:
- Multi-instance Redis Pub/Sub SSE broadcast fan-out (current `InMemoryTrackingRouter` is single-instance with bounded sequence/status caches)
- Gateway/WAF edge rate limiting ahead of Tomcat (application-level rate limiting is now Redis-backed via Lua scripts)
- Trusted restaurant menu catalogue pricing validation (Phase 2 uses provisional client-supplied `unit_price`)
- Zero-downtime dual-secret HMAC webhook rotation
- External commercial LLM provider live verification (implemented via `OpenAiCompatibleLlmClient`, tested against local embedded JDK `HttpServer` / deterministic fallback)
- Automated CVE scanning (Trivy / OWASP Dependency-Check in CI)

*(Completed since Phase 7: explicit env-driven CORS allowlist via `CORS_ALLOWED_ORIGINS`, public cloud deployment on Railway + Vercel, Redis-backed distributed rate limiting, max-2 compatible order batching with batch-aware ETA, and opt-in surge-aware assignment — bonus features verified locally and pending Railway redeploy.)*

---

## 8. Key Architectural Trade-offs

| Decision | Chosen Option | Alternative Rejected | Rationale & Trade-off |
|---|---|---|---|
| System topology | Package-by-feature modular monolith | Microservices | Zero inter-service RPC latency, single ACID PostgreSQL transaction boundary for orders/outbox/offers, lower ops cost; requires discipline on package interfaces when splitting later. |
| Spatial rider store | Redis 7 `GEO` + Lua (`ZSET` / `HASH`) | PostgreSQL / PostGIS writes per ping | Eliminates high-frequency DB write amplification (`5s` pings stay in memory with O(log N) expiry); trades durability of historical pings (rebuilt cleanly on live pings after Redis restart). |
| Async dispatch queue | PostgreSQL transactional outbox + `FOR UPDATE SKIP LOCKED` | Kafka / RabbitMQ | Guarantees zero lost `READY` events without dual-write bugs or running a separate broker cluster; slightly higher DB polling overhead (`1s` interval), ideal up to city-scale MVP. |
| Real-time updates | SSE (`SseEmitter` + authenticated `fetch()` stream) | WebSockets | One-way server→client tracking fits HTTP/2 proxies and auto-reconnect cleanly with simpler state; lacks bidirectional chat (handled via `POST /api/support/ask`). |
| SSE fan-out | Bounded single-instance `InMemoryTrackingRouter` | Redis Pub/Sub broker | Simplifies single-replica evaluation deployment with zero extra subscriber complexity; must be swapped for Redis Pub/Sub before scaling horizontally past 1 API instance. |
| Cross-origin security | Explicit `CORS_ALLOWED_ORIGINS` allowlist (no `*`) | Wildcard `*` CORS | Prevents untrusted sites from making cross-origin authenticated calls; requires listing each deployed frontend domain in Railway env vars. |
| Frontend JWT storage | `sessionStorage` + Bearer header | `localStorage` or query-param JWT | Reduces cross-session token persistence and keeps JWTs out of URL/access logs; trade-off is re-login per new tab and XSS mitigation discipline (no raw HTML injection). |
| API response format | Uniform `ApiResponse<T>` envelope | Flat per-endpoint root JSON | Consistent error/success handling across all 32 operations and frontend Axios interceptors; evaluators must read `data.*`. |
| AI support runtime | Service-backed tools + regex grounding + `DETERMINISTIC_FALLBACK` | Direct DB access / mandatory paid LLM | Prevents hallucinations, SQL exposure, and vendor outages (`$0` runtime when `AI_ENABLED=false`); prose is templated rather than free-form when fallback is active. |
