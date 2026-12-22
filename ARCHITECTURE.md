# Tomato Live — Architecture Documentation

## 1. Modular Monolith Overview

Tomato Live is architected as a **package-by-feature modular monolith** targeting 50,000 daily orders, 100+ concurrent riders, and 300 simultaneous dispatch requests in a single city.

A modular monolith was chosen over early microservices for Phase 1 because:
- Domain boundaries (`user`, `customer`, `restaurant`, `rider`, `admin`) remain cleanly encapsulated by feature package while sharing ACID transactions inside PostgreSQL.
- Zero distributed network serialization or cross-service Saga overhead is incurred during initial development.
- Feature packages interact strictly through service contracts and domain IDs, enabling clean extraction into independent services later if specific modules (e.g., rider telemetry or dispatch) demand isolated scaling.

---

## 2. Component Diagram (Phase 1 Implemented vs Planned)

```mermaid
flowchart TB
    Client["Web / Mobile / Swagger UI (/docs)"] --> SecurityFilter["JwtAuthenticationFilter + SecurityConfig"]
    SecurityFilter --> AuthCtrl["AuthController (/api/auth/*)"]
    SecurityFilter --> UserCtrl["UserController (/api/users/me)"]
    SecurityFilter --> CustomerCtrl["CustomerController (/api/customers/me)"]
    SecurityFilter --> RestaurantCtrl["RestaurantController (/api/restaurants/me)"]
    SecurityFilter --> RiderCtrl["RiderController (/api/riders/me)"]
    SecurityFilter --> AdminCtrl["AdminController (/api/admin/*)"]

    AuthCtrl --> AuthSvc["AuthService"]
    AuthSvc --> JwtSvc["JwtService (HMAC-SHA256)"]
    AuthSvc --> UserRepo["UserRepository"]
    AuthSvc --> CustomerRepo["CustomerRepository"]
    AuthSvc --> RestaurantRepo["RestaurantRepository"]
    AuthSvc --> RiderRepo["RiderRepository"]

    UserCtrl --> UserSvc["UserService"]
    CustomerCtrl --> CustomerSvc["CustomerService"]
    RestaurantCtrl --> RestaurantSvc["RestaurantService"]
    RiderCtrl --> RiderSvc["RiderService"]
    AdminCtrl --> AdminSvc["AdminService"]
    Bootstrap["AdminBootstrapRunner"] --> AdminBootSvc["AdminBootstrapService"]

    UserSvc --> UserRepo
    CustomerSvc --> CustomerRepo
    RestaurantSvc --> RestaurantRepo
    RiderSvc --> RiderRepo
    AdminSvc --> UserRepo
    AdminBootSvc --> UserRepo

    UserRepo --> Postgres[("PostgreSQL 16 (Flyway Managed)")]
    CustomerRepo --> Postgres
    RestaurantRepo --> Postgres
    RiderRepo --> Postgres
```

---

## 3. Initial Database ER Diagram (Implemented in `V1__initial_schema.sql`)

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

    USERS ||--o| CUSTOMERS : "has profile"
    USERS ||--o| RESTAURANTS : "owns profile"
    USERS ||--o| RIDERS : "operates as"
```

---

## 4. Authentication Flow

```mermaid
sequenceDiagram
    actor Client
    participant Filter as JwtAuthenticationFilter
    participant Auth as AuthController / AuthService
    participant DB as PostgreSQL
    participant JWT as JwtService

    Client->>Auth: POST /api/auth/register (CUSTOMER/RESTAURANT/RIDER)
    Auth->>DB: Check unique LOWER(email), save User (BCrypt) + Role Profile
    DB-->>Auth: Committed UUIDs
    Auth-->>Client: 201 Created (ApiResponse<UserResponse>)

    Client->>Auth: POST /api/auth/login (email, password)
    Auth->>DB: Load UserPrincipal + verify BCrypt & active=true
    Auth->>JWT: Sign HS256 JWT (sub=userId, email, role, exp)
    JWT-->>Auth: Signed Bearer JWT
    Auth-->>Client: 200 OK (ApiResponse<AuthResponse>)

    Client->>Filter: GET /api/customers/me (Authorization: Bearer JWT)
    Filter->>JWT: Verify signature, issuer, expiration
    Filter->>DB: Load UserPrincipal by userId, verify active=true & role match
    Filter-->>Auth: SecurityContext populated -> 200 OK / 403 / 401
```

---

## 5. Key Technology Trade-Offs

| Decision | Trade-Off | Rationale |
|---|---|---|
| **UUID Primary Keys** | Larger index footprint than `BIGINT` | Prevents sequential ID enumeration across public APIs and simplifies future shard/service extraction |
| **UTC `TIMESTAMPTZ` Everywhere** | Requires consistent timezone discipline (`hibernate.jdbc.time_zone: UTC`) | Eliminates DST and local timezone skew across order/dispatch events |
| **Stateless JWT + DB Active Check** | Single indexed primary-key lookup per authenticated request | Keeps auth horizontally stateless while guaranteeing deactivated users' tokens fail immediately |
| **`spring.jpa.open-in-view: false`** | Requires explicit `@Transactional` service boundaries | Prevents long-lived HTTP requests from exhausting the HikariCP connection pool under 50k/day load |
| **Flyway + `ddl-auto: validate`** | Schema changes require explicit SQL migrations | Guarantees production schema stability and prevents silent Hibernate DDL drift |

---

## 6. Planned Future Modules (Not Yet Implemented)

The following capabilities are intentionally deferred to Phases 2–8 and are **not** present in Phase 1:

- **Phase 2:** Restaurant menus, food catalog, cart, and core order lifecycle state machine
- **Phase 3–4:** Real-time rider location ingestion (Redis geospatial), WebSocket telemetry, and concurrent rider dispatch engine
- **Phase 5–6:** Idempotent payment processing, webhooks, and Kafka event-driven outbox
- **Phase 7–8:** AI-powered customer support, rate limiting, observability dashboards, and load-test hardening
