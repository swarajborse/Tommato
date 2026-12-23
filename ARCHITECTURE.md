# Tomato Live — Architecture Documentation

## 1. Modular Monolith Overview

Tomato Live is architected as a **package-by-feature modular monolith** targeting 50,000 daily orders, 100+ concurrent riders, and 300 simultaneous dispatch requests in a single city.

A modular monolith keeps domain modules (`user`, `customer`, `restaurant`, `rider`, `admin`, `order`) isolated by package boundaries while sharing PostgreSQL ACID transactions and explicit port abstractions (such as `OrderPaymentEligibilityChecker` for Phase 3 payments).

---

## 2. Component Diagram (Phases 1 & 2 Implemented)

```mermaid
flowchart TB
    Client["Web / Mobile / Swagger UI (/docs)"] --> SecurityFilter["JwtAuthenticationFilter + SecurityConfig"]
    SecurityFilter --> AuthCtrl["AuthController (/api/auth/*)"]
    SecurityFilter --> UserCtrl["UserController (/api/users/me)"]
    SecurityFilter --> CustomerCtrl["CustomerController (/api/customers/me)"]
    SecurityFilter --> RestaurantCtrl["RestaurantController (/api/restaurants/me)"]
    SecurityFilter --> RiderCtrl["RiderController (/api/riders/me)"]
    SecurityFilter --> AdminCtrl["AdminController (/api/admin/*)"]
    SecurityFilter --> OrderCtrl["OrderController (/api/orders/*)"]

    AuthCtrl --> AuthSvc["AuthService"]
    AuthSvc --> JwtSvc["JwtService"]
    OrderCtrl --> OrderSvc["OrderService"]
    OrderCtrl --> OrderStatusSvc["OrderStatusService"]

    OrderSvc --> PricingSvc["OrderPricingService (BigDecimal)"]
    OrderSvc --> HashSvc["OrderRequestHashService (SHA-256)"]
    OrderSvc --> CreationTxSvc["OrderCreationTxService (REQUIRES_NEW)"]

    OrderStatusSvc --> StateMachine["OrderStateMachine"]
    OrderStatusSvc --> PaymentPort["OrderPaymentEligibilityChecker (Phase 3 Boundary)"]

    CreationTxSvc --> OrderRepo["OrderRepository"]
    CreationTxSvc --> IdemRepo["OrderIdempotencyRepository"]
    CreationTxSvc --> HistoryRepo["OrderStatusHistoryRepository"]
    OrderStatusSvc --> OrderRepo
    OrderStatusSvc --> HistoryRepo

    OrderRepo --> Postgres[("PostgreSQL 16 (Flyway V1 + V2)")]
    IdemRepo --> Postgres
    HistoryRepo --> Postgres
```

---

## 3. Database ER Diagram (`V1__initial_schema.sql` + `V2__order_management.sql`)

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
        boolean active
        timestamptz created_at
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
```

---

## 4. Order State Machine & Cancellation Policy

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

## 5. Order Creation & Idempotency Flow

```mermaid
sequenceDiagram
    actor Customer
    participant Ctrl as OrderController
    participant Coord as OrderService (Non-TX)
    participant Tx as OrderCreationTxService (REQUIRES_NEW)
    participant DB as PostgreSQL

    Customer->>Ctrl: POST /api/orders + Idempotency-Key
    Ctrl->>Coord: createOrder(key, request, principal)
    Coord->>Coord: Server BigDecimal pricing + SHA-256 request_hash
    Coord->>Tx: Fast-path readOnly lookup (customer_id, key)
    alt Existing key found
        Tx-->>Coord: Replay if hash matches, or 409 IDEMPOTENCY_CONFLICT
    else New key
        Coord->>Tx: createOrderAtomically() in REQUIRES_NEW TX
        Tx->>DB: INSERT orders, order_items, history, order_idempotency
        alt Concurrent unique constraint violation (23505)
            DB-->>Tx: Rollback REQUIRES_NEW TX cleanly
            Tx-->>Coord: DataIntegrityViolationException
            Coord->>Tx: Fresh readOnly lookup on committed row
            Tx-->>Coord: Replay order (same hash) or 409 conflict (different hash)
        else Success
            DB-->>Tx: Commit atomically
            Tx-->>Coord: 201 Created OrderResponse
        end
    end
```

---

## 6. Transaction & Concurrency Strategy

1. **Idempotent Order Creation:**
   - Outer `OrderService.createOrder` stays outside a Spring transaction so `OrderCreationTxService.createOrderAtomically` can run inside `Propagation.REQUIRES_NEW`.
   - When concurrent identical requests race, PostgreSQL's unique index (`uq_orders_customer_idempotency` and `uq_order_idempotency_customer_key`) serializes the losers and rolls back their `REQUIRES_NEW` transaction without tainting an outer Hibernate session (`25P02`).
   - `OrderService` catches `DataIntegrityViolationException` and performs a fresh `readOnly` lookup to return the committed winner order or throw `409 Conflict` if the payload hash differed.
2. **Row-Locked Status Transitions (`OrderStatusService`):**
   - Acquires PostgreSQL `SELECT ... FROM orders WHERE id = ? FOR UPDATE` (`LockModeType.PESSIMISTIC_WRITE`) solely on the `orders` row (no `JOIN FETCH` lock contention on `restaurants` or `customers`).
   - Validates ownership/role, current status, `OrderStateMachine`, cancellation policy, and `OrderPaymentEligibilityChecker`, then updates `orders.status` (`saveAndFlush` so `@PreUpdate` updates `updated_at`) and inserts `order_status_history` in the same atomic transaction.
3. **Authentication & Key Trade-Offs (Phase 1 Preserved):**
   - UUID PKs prevent enumeration; UTC `TIMESTAMPTZ` avoids timezone drift; `open-in-view: false` prevents HikariCP pool starvation.

---

## 7. Planned Future Modules (Not Yet Implemented)

The following capabilities remain deferred to Phases 3–8:
- **Phase 3:** Payment intent/checkout processing, gateway webhooks, and DB-backed `OrderPaymentEligibilityChecker` implementation
- **Phase 4+:** Trusted restaurant menu/catalogue price verification
- **Phase 5–6:** Real-time rider telemetry (Redis geospatial), WebSocket updates, concurrent rider assignment, and `READY -> PICKED_UP -> DELIVERED` transitions
- **Phase 7–8:** Kafka outbox/event streaming, AI customer support, and high-concurrency load verification
