# Tomato Live — Backend

Tomato Live is a high-reliability food delivery backend built to scale to **50,000 daily orders** in a single city.

- **Phase 1** established the modular monolith, PostgreSQL + Flyway schema governance, stateless JWT authentication, BCrypt password hashing, RBAC, request validation, uniform API envelopes, and OpenAPI/Swagger (`/docs`).
- **Phase 2** adds **Order Management, State Machine & Idempotency**: idempotent order placement (`POST /api/orders`), server-authoritative `BigDecimal` pricing, item snapshots, locked order lifecycle transitions (`POST /api/orders/{id}/status`), chronological status history, and a Phase 3 payment eligibility integration boundary.

---

## Technology Stack

- **Language & Runtime:** Java 21
- **Framework:** Spring Boot 3.5.7 (Web, Security, Data JPA, Validation, Actuator)
- **Database & Migrations:** PostgreSQL 16 + Flyway (`11.7.2`) + HikariCP
- **Security & Auth:** Spring Security + JJWT (`0.12.7`, HMAC-SHA256) + BCrypt
- **API Documentation:** Springdoc OpenAPI (`2.8.13`, Swagger UI at `/docs`)
- **Build & Testing:** Maven / Maven Wrapper, JUnit 5, Mockito, Testcontainers (PostgreSQL)
- **Containers:** Docker multi-stage build + Docker Compose

---

## Architecture Overview

Package-by-feature modular monolith under `com.tomato`:

```text
com.tomato
├── TomatoApplication.java
├── config/       # SecurityConfig, OpenApiConfig, JacksonConfig, StartupSecretsValidator
├── common/       # ApiResponse, ApiError, FieldErrorDetail, GlobalExceptionHandler, validators, enums
├── security/     # JwtService, JwtProperties, JwtAuthenticationFilter, AuthController, AuthService, UserPrincipal
├── user/         # User entity, Role enum, UserRepository, UserService, UserController, user DTOs
├── customer/     # Customer entity, CustomerRepository, CustomerService, CustomerController, DTOs
├── restaurant/   # Restaurant entity, RestaurantRepository, RestaurantService, RestaurantController, DTOs
├── rider/        # Rider entity, RiderRepository, RiderService, RiderController, DTOs
├── admin/        # AdminBootstrapRunner, AdminBootstrapService, AdminService, AdminController, DTOs
└── order/        # Order, OrderItem, OrderStatusHistory, OrderIdempotency, OrderStateMachine, OrderPricingService,
                  # OrderRequestHashService, OrderCreationTxService, OrderService, OrderStatusService,
                  # OrderPaymentEligibilityChecker, OrderController
```

See [ARCHITECTURE.md](ARCHITECTURE.md) for component, ER, idempotency, and state machine diagrams.

---

## Prerequisites

- **Java 21** (Temurin/OpenJDK 21+)
- **Docker & Docker Compose** (required for containerized Postgres and Testcontainers integration tests)
- **Maven Wrapper** (`./mvnw` on Linux/macOS or `.\mvnw.cmd` on Windows — included in repo)

---

## Environment Configuration

Copy `.env.example` to `.env` for local development (never commit `.env`):

```bash
cp .env.example .env
```

Required environment variables:

| Variable | Description | Notes |
|---|---|---|
| `DATABASE_URL` | PostgreSQL JDBC URL | Example: `jdbc:postgresql://localhost:5432/tomato_live` |
| `DATABASE_USERNAME` | PostgreSQL username | Required |
| `DATABASE_PASSWORD` | PostgreSQL password | Required (startup fails in `prod` if blank) |
| `JWT_SECRET` | HMAC-SHA256 signing secret | Minimum 32 UTF-8 bytes (256 bits) required at startup |
| `JWT_EXPIRATION` | Token TTL in milliseconds | Default `3600000` (1 hour) |
| `ADMIN_EMAIL` | Bootstrap admin email | Optional in `local`, mandatory in `prod` |
| `ADMIN_PASSWORD` | Bootstrap admin password | Optional in `local`, mandatory in `prod` |

---

## Running Locally

### 1. Start PostgreSQL with Docker Compose

```bash
docker compose up -d postgres
```

*(If host port `5432` is already in use locally, set `POSTGRES_PORT=5433` in `.env` and update `DATABASE_URL` accordingly.)*

### 2. Start the Spring Boot Application

On Linux/macOS:
```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

On Windows PowerShell:
```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

Flyway automatically runs `V1__initial_schema.sql` and `V2__order_management.sql` on startup, and Hibernate verifies the schema (`ddl-auto: validate`).

### 3. Run the Full Stack via Docker Compose

```bash
docker compose up --build -d
```

---

## Swagger & Health Endpoints

- **Swagger UI:** `http://localhost:8080/docs`
- **OpenAPI JSON:** `http://localhost:8080/v3/api-docs`
- **Health Check:** `http://localhost:8080/actuator/health`

In Swagger UI, click **Authorize** and enter your JWT token from `POST /api/auth/login`.

---

## API Examples

### Authentication
```bash
# Register Customer
curl -X POST http://localhost:8080/api/auth/register \
  -H "Content-Type: application/json" \
  -d '{
    "name": "Test Customer",
    "email": "customer@example.com",
    "password": "StrongPassword123",
    "phone": "9876543210",
    "role": "CUSTOMER"
  }'

# Login
curl -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{
    "email": "customer@example.com",
    "password": "StrongPassword123"
  }'
```

### Order Management (Phase 2)

> **Provisional Pricing Notice (Phase 2):** Menu/catalogue integration is deferred outside Phase 2. Item names and `unit_price` values submitted to `POST /api/orders` are stored as provisional snapshots while subtotals and `total` are computed strictly on the server with `BigDecimal`. Production ordering must validate prices against a trusted restaurant catalogue prior to payment.

#### Create Order (CUSTOMER only, requires `Idempotency-Key`)
```bash
curl -X POST http://localhost:8080/api/orders \
  -H "Authorization: Bearer <CUSTOMER_JWT>" \
  -H "Idempotency-Key: order-req-001" \
  -H "Content-Type: application/json" \
  -d '{
    "restaurant_id": "<RESTAURANT_UUID>",
    "items": [
      {"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00},
      {"item_name": "Cold Coffee", "quantity": 1, "unit_price": 100.00}
    ],
    "delivery_address": "Sample delivery address",
    "delivery_latitude": 19.8762,
    "delivery_longitude": 75.3433
  }'
```

- Replaying the same `Idempotency-Key` and payload returns the original order (`201`).
- Reusing the same `Idempotency-Key` with a different payload returns `409 Conflict` (`IDEMPOTENCY_CONFLICT`).

#### Get Order Details & History
```bash
curl http://localhost:8080/api/orders/<ORDER_UUID> \
  -H "Authorization: Bearer <JWT>"

curl http://localhost:8080/api/orders/<ORDER_UUID>/history \
  -H "Authorization: Bearer <JWT>"
```

#### Transition Order Status
```bash
curl -X POST http://localhost:8080/api/orders/<ORDER_UUID>/status \
  -H "Authorization: Bearer <JWT>" \
  -H "Content-Type: application/json" \
  -d '{
    "status": "CANCELLED",
    "reason": "Customer requested cancellation"
  }'
```

- **Lifecycle:** `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, plus policy-governed cancellation (`CANCELLED`).
- **Payment Eligibility:** `PLACED -> ACCEPTED` is blocked (`409 PAYMENT_REQUIRED`) unless `OrderPaymentEligibilityChecker` reports `PAID` (default Phase 2 implementation treats missing payments as unpaid).
- **Ownership Policy:** Non-owning customers/restaurants receive a consistent non-disclosing `404 Not Found`; `RIDER` access returns `403 Forbidden` until Phase 5 dispatch.

---

## Running Tests

Unit tests only (fast, no Docker required):
```bash
./mvnw test
```

Full suite (unit tests + Testcontainers PostgreSQL integration tests):
```bash
./mvnw verify
```

---

## Development Status

- **Phase 1 (Complete):** Repository foundation, PostgreSQL + Flyway schema, JWT authentication, BCrypt, RBAC, Admin bootstrap, Jakarta validation, standard API envelopes, OpenAPI `/docs`, Docker setup, and automated tests.
- **Phase 2 (Complete):** Order entities & `V2__order_management.sql`, `BigDecimal` pricing calculation, deterministic SHA-256 idempotency + PostgreSQL unique constraints, pessimistic-locked state machine (`OrderStateMachine`), cancellation & payment eligibility boundaries, order endpoints, and concurrency/integration test suites.
- **Planned (Phases 3–8):** Payment processing & webhook verification (Phase 3), menu catalogue integration, real-time rider location tracking & concurrent dispatch engine (Phase 5/6), Kafka/Redis eventing, WebSockets, and AI customer support.
