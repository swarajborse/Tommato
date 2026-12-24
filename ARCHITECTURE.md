# Tomato Live — Architecture Documentation

## 1. Modular Monolith Overview

Tomato Live is architected as a **package-by-feature modular monolith** targeting 50,000 daily orders, 100+ concurrent riders, and 300 simultaneous dispatch requests in a single city.

Domain modules (`user`, `customer`, `restaurant`, `rider`, `admin`, `order`, `payment`) remain isolated behind explicit package boundaries and interfaces (`OrderPaymentEligibilityChecker` for payments; `RiderLocationQueryService` and `RiderDispatchEligibilityService` for future Phase 5 dispatch).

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

## 3. Component Diagram (Phases 1–4 Implemented)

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
    SecurityFilter --> AdminCtrl["AdminController + AdminRiderController (/api/admin/*)"]
    SecurityFilter --> OrderCtrl["OrderController (/api/orders/*)"]
    SecurityFilter --> PayCtrl["PaymentController (/api/payments/*)"]

    OrderCtrl --> OrderSvc["OrderService + OrderStatusService"]
    OrderSvc --> PaymentPort["OrderPaymentEligibilityChecker"]
    PaymentPort <|.. EligibilityImpl["DatabaseOrderPaymentEligibilityChecker"]

    PayCtrl --> PaymentSvc["PaymentService (MockPaymentProvider)"]
    WebhookCtrl --> WebhookSvc["PaymentWebhookService (Raw-Body HMAC-SHA256)"]

    RiderLocCtrl --> RiderLocSvc["RiderLocationService"]
    RiderLocSvc --> LocStore["RedisRiderLocationStore (Atomic Lua)"]
    AdminCtrl --> LocQuery["RedisRiderLocationQueryService (GEOSEARCH)"]
    AdminCtrl --> EligSvc["DefaultRiderDispatchEligibilityService"]
    Monitor["RiderOfflineMonitor (@Scheduled)"] --> OfflineSvc["RiderOfflineDetectionService"]
    OfflineSvc --> LocStore

    OrderSvc --> Postgres[("PostgreSQL 16 (Flyway V1-V4)")]
    PaymentSvc --> Postgres
    WebhookSvc --> Postgres
    RiderLocSvc --> Postgres
    OfflineSvc --> Postgres
    LocStore --> Redis[("Redis 7 (GEO / ZSET / HASH)")]
```

---

## 4. Database ER Diagram (`V1`–`V4__rider_management_extensions.sql`)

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
        varchar status
        numeric total
        varchar currency
        text delivery_address
        double delivery_latitude
        double delivery_longitude
        varchar idempotency_key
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

    USERS ||--o| CUSTOMERS : "has profile"
    USERS ||--o| RESTAURANTS : "owns profile"
    USERS ||--o| RIDERS : "operates as"
    CUSTOMERS ||--o{ ORDERS : "places"
    RESTAURANTS ||--o{ ORDERS : "receives"
    ORDERS ||--|{ ORDER_ITEMS : "contains snapshot"
    ORDERS ||--o{ ORDER_STATUS_HISTORY : "records audit"
    USERS ||--o{ ORDER_STATUS_HISTORY : "changed by"
    CUSTOMERS ||--o{ ORDER_IDEMPOTENCY : "scopes key"
    ORDERS ||--o{ ORDER_IDEMPOTENCY : "binds result"
    ORDERS ||--o{ PAYMENTS : "settles via"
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
    READY --> PICKED_UP: Phase 5 Dispatch (deferred)
    READY --> CANCELLED: ADMIN before dispatch (CUSTOMER forbidden)
    PICKED_UP --> DELIVERED: Phase 5 Dispatch (deferred)
    DELIVERED --> [*]
    CANCELLED --> [*]
```

---

## 6. Transaction, Concurrency & Redis Strategy

1. **High-Frequency Rider Telemetry (`RiderLocationService` + `RedisRiderLocationStore`):**
   - `RiderLocationService.updateRiderLocation` executes a brief read-only PostgreSQL transaction to verify ownership and durable state, releases the DB connection before Redis I/O, and executes an atomic Lua script updating `tomato:riders:geo`, `tomato:riders:last_seen`, and `tomato:riders:availability` in one round-trip.
   - PostgreSQL `riders.availability_status` is updated only when status transitions (e.g. `OFFLINE -> AVAILABLE`) using compare-and-set style guards so steady-state 5-second pings trigger zero PostgreSQL writes.
   - If Redis is unreachable, `RedisRiderLocationStore` throws `ServiceUnavailableException` (`503 SERVICE_UNAVAILABLE`) without falling back to stale relational coordinates.
2. **Offline Detection (`RiderOfflineDetectionService`):**
   - Runs periodically using injectable `Clock` (`systemUtcClock` in prod) and an atomic Lua sweep over `ZRANGEBYSCORE tomato:riders:last_seen -inf cutoffEpochMs`, removing stale members from both `last_seen` and `geo`, marking Redis availability `OFFLINE`, and executing one batch PG `UPDATE` only when expired riders are found.
   - Even before the sweep runs, `RedisRiderLocationQueryService` and `DefaultRiderDispatchEligibilityService` reject expired heartbeats in real time.
3. **Order Idempotency, Status Locking & Payment Webhook Durability (Phases 2–3 Preserved):**
   - `REQUIRES_NEW` transaction boundaries, `SELECT ... FOR UPDATE` row locks (orders locked before payments), partial unique `uq_payments_order_succeeded`, and raw-body HMAC-SHA256 verification remain intact.

---

## 7. Planned Future Modules (Not Yet Implemented)

The following capabilities remain deferred to Phases 5–8:
- **Phase 5:** Concurrent dispatch engine, rider offers/acceptance, atomic `assigned_order_count` increments (`<= capacity`), and `READY -> PICKED_UP -> DELIVERED` transitions
- **Phase 6+:** WebSockets, real-time tracking streams, Kafka event/outbox pipelines, trusted menu catalogue pricing, and AI customer support
