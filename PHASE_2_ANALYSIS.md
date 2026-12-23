# Phase 2 Repository Analysis & Design — Order Management, State Machine & Idempotency

## 1. Existing Implementation Summary

Phase 1 (commits `788744e`, `4315b61`, `9d6ed5c` on `main`) established a working modular monolith under `com.tomato` using Java 21, Spring Boot `3.5.7`, PostgreSQL 16, Flyway `11.7.2`, Spring Security, JJWT `0.12.7`, and Springdoc OpenAPI `2.8.13`:

- **Auth & RBAC:** `SecurityConfig` configures stateless JWT authentication (`JwtAuthenticationFilter`), BCrypt password hashing, role-gated prefixes (`/api/customers/**`, `/api/restaurants/**`, `/api/riders/**`, `/api/admin/**`), `@EnableMethodSecurity`, and `RestAuthenticationEntryPoint`/`RestAccessDeniedHandler`.
- **Identity & Profiles:** `users`, `customers`, `restaurants`, and `riders` tables created by `V1__initial_schema.sql` with UUID primary keys, UTC `TIMESTAMPTZ` columns, and Hibernate `ddl-auto: validate`.
- **API Contracts & Exceptions:** Unified `ApiResponse<T>` / `ApiError` envelope via `GlobalExceptionHandler` (`@RestControllerAdvice`) and custom Jakarta validators.
- **Baseline Test Suite:** Executed `.\mvnw.cmd -B verify` prior to Phase 2 changes — **20 / 20 unit tests** and **18 / 18 Testcontainers PostgreSQL integration tests** passed cleanly.

---

## 2. Existing Order-Related Functionality

No order-related code exists in Phase 1:
- No `com.tomato.order` package exists.
- No `orders`, `order_items`, `order_status_history`, or `order_idempotency` tables or Flyway migrations exist yet.
- No payment or dispatch modules exist yet.

---

## 3. Architectural & Database Considerations Identified

1. **Principal ID vs Domain Profile ID:** `UserPrincipal.getId()` holds `users.id`, whereas order ownership requires `customers.id` (resolved via `CustomerRepository.findByUserId`) and `restaurants.id` (resolved via `RestaurantRepository.findByUserId`). Meanwhile, `order_status_history.changed_by` should reference `users(id)` so any actor (`CUSTOMER`, `RESTAURANT`, `ADMIN`) is auditable uniformly.
2. **JSON Naming Compatibility:** Phase 1 responses use camelCase (`accessToken`, `createdAt`), whereas Phase 2 order endpoint contracts specify snake_case (`restaurant_id`, `unit_price`, `customer_id`, `created_at`) alongside `id`, `status`, `total`. Using explicit `@JsonProperty` / `@JsonAlias` annotations on order DTOs satisfies Phase 2 contracts without modifying global `JacksonConfig` or breaking Phase 1 endpoints.
3. **PostgreSQL Transaction Abort (`25P02`) on Constraint Conflicts:** Catching `DataIntegrityViolationException` inside the same `@Transactional` method prevents subsequent reads in PostgreSQL. Therefore, atomic order + idempotency insertion must run inside a dedicated `REQUIRES_NEW` transaction boundary, with conflict resolution reading committed state in a fresh read-only transaction.
4. **Test Isolation with Shared Testcontainers:** Existing Phase 1 integration tests delete `customers` and `restaurants` in `@BeforeEach`. Phase 2 integration tests must delete child order records in `@BeforeEach`/`@AfterEach` so Phase 1 `ON DELETE RESTRICT` boundaries remain clean.

---

## 4. Database Changes Required (`V2__order_management.sql`)

A new additive migration `src/main/resources/db/migration/V2__order_management.sql` (`V1__initial_schema.sql` stays untouched) will create:

- **`orders`:** `id` (UUID PK), `customer_id` (FK -> `customers.id`), `restaurant_id` (FK -> `restaurants.id`), `status` (`VARCHAR(32)` + `CHECK`), `total` (`NUMERIC(12,2) CHECK (total > 0)`), `currency` (`VARCHAR(3)`), `delivery_address` (`TEXT`), `delivery_latitude`/`delivery_longitude` (`DOUBLE PRECISION` with coordinate range checks), `idempotency_key` (`VARCHAR(128)`), `created_at`/`updated_at` (`TIMESTAMPTZ`), indexes on `customer_id`, `restaurant_id`, `status`, `created_at`, and unique constraint on `(customer_id, idempotency_key)`.
- **`order_items`:** `id` (UUID PK), `order_id` (FK -> `orders.id ON DELETE CASCADE`), `item_name`, `quantity` (`> 0`), `unit_price` (`NUMERIC(12,2) > 0`), `subtotal` (`NUMERIC(12,2) > 0`), index on `order_id`.
- **`order_status_history`:** `id` (UUID PK), `order_id` (FK -> `orders.id ON DELETE CASCADE`), `previous_status`, `new_status`, `changed_by` (FK -> `users.id`), `reason`, `created_at` (`TIMESTAMPTZ`), index on `(order_id, created_at)`.
- **`order_idempotency`:** `id` (UUID PK), `customer_id` (FK -> `customers.id`), `idempotency_key` (`VARCHAR(128)`), `request_hash` (`VARCHAR(64)` SHA-256 hex), `order_id` (FK -> `orders.id ON DELETE CASCADE`), `response_status` (`INTEGER`), `created_at` (`TIMESTAMPTZ`), unique constraint `(customer_id, idempotency_key)`.

---

## 5. Proposed Order Lifecycle & Payment Integration

Lifecycle:
`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`

Cancellation policy:
- `PLACED -> CANCELLED`: Permitted for owning `CUSTOMER` and `ADMIN` (with reason).
- `ACCEPTED -> CANCELLED`: Permitted for owning `CUSTOMER` and `ADMIN` under configured cancellation policy (`allow-cancel-after-accept=true`).
- `READY -> CANCELLED`: Disallowed for `CUSTOMER`; permitted only for `ADMIN` when configured (`allow-admin-cancel-when-ready=true`) and before rider assignment (all orders are unassigned in Phase 2).
- `PICKED_UP -> CANCELLED`, `DELIVERED -> CANCELLED`, and transitions out of `DELIVERED` / `CANCELLED`: Rejected with **HTTP 409**.
- Invalid state transitions (e.g., `PLACED -> DELIVERED`, `PLACED -> READY`, `READY -> PLACED`, `DELIVERED -> ACCEPTED`, `CANCELLED -> ACCEPTED`): Rejected with **HTTP 409**.

Payment eligibility boundary:
- Introduce `OrderPaymentEligibilityChecker` interface in `com.tomato.order.service` returning `PaymentEligibilityStatus` (`PAID`, `PENDING`, `FAILED`, `NOT_FOUND`).
- Default Phase 2 bean (`Phase2UnpaidOrderEligibilityChecker`) returns `NOT_FOUND` because Phase 3 payment processing is not implemented yet — missing payment records never count as paid, and no fake payment success is generated. Both `RESTAURANT` and `ADMIN` are blocked with **HTTP 409** when attempting `PLACED -> ACCEPTED` on an unpaid order.

---

## 6. Idempotency & Concurrency Design

1. Require non-blank `Idempotency-Key` header (`<= 128` chars) on `POST /api/orders` (`400` if missing/blank).
2. Canonicalize `(restaurant_id, normalized currency, normalized delivery_address, delivery_latitude, delivery_longitude, ordered items with normalized name, quantity, and BigDecimal unit_price)` into a deterministic SHA-256 hex `request_hash`.
3. Fast-path check in read-only transaction: if `(customer_id, idempotency_key)` exists, return stored order if `request_hash` matches, or reject with **HTTP 409** if `request_hash` differs.
4. Execute order creation (`orders`, `order_items`, initial `order_status_history`, and `order_idempotency`) inside an isolated `REQUIRES_NEW` transaction.
5. On `DataIntegrityViolationException` from concurrent identical or conflicting requests, resolve against the committed `order_idempotency` record in a fresh read-only transaction (replay on hash match, **HTTP 409** on payload mismatch).
6. Status transitions acquire a PostgreSQL row lock (`SELECT ... FOR UPDATE` via `@Lock(LockModeType.PESSIMISTIC_WRITE)`) before reading current status, validating authorization and state machine rules, updating `orders.status`, and inserting `order_status_history` atomically.

---

## 7. Authorization Rules

- `POST /api/orders`: Only `ROLE_CUSTOMER`; `customer_id` derived solely from JWT `UserPrincipal`.
- `GET /api/orders/{id}` & `GET /api/orders/{id}/history`: Owning `CUSTOMER`, owning `RESTAURANT`, or `ADMIN`. Non-owners (`CUSTOMER`/`RESTAURANT`) receive a consistent **HTTP 404** (non-disclosing ownership policy); `RIDER` receives **HTTP 403** until Phase 5 dispatch.
- `POST /api/orders/{id}/status`:
  - `CUSTOMER`: Only own orders, only target `CANCELLED`.
  - `RESTAURANT`: Only own orders, only targets `ACCEPTED` and `READY` (never `PICKED_UP`/`DELIVERED`, returned as **403**).
  - `ADMIN`: Permitted administrative transitions (`ACCEPTED`, `READY`, `CANCELLED`) with mandatory non-blank reason; still bound by payment and assignment invariants.
  - `RIDER`: **403 Forbidden** in Phase 2.

---

## 8. Test Strategy

- **Unit tests (Mockito):** `OrderPricingServiceTest`, `OrderStateMachineTest`, `OrderRequestHashServiceTest`, `OrderServicePaymentEligibilityTest`.
- **PostgreSQL Testcontainers Integration tests:**
  - Flyway `V2__order_management.sql` schema, indexes, FK, check, and unique constraints verification.
  - `POST /api/orders` creation, pricing integrity, client total tamper resistance, restaurant active checks, validation boundaries.
  - Idempotency replay, payload conflict (`409`), multi-threaded concurrent identical requests (`ExecutorService` + `CountDownLatch`), and concurrent conflicting-payload requests.
  - State machine legal/illegal transitions, payment eligibility enforcement (`NOT_FOUND`, `PENDING`, `FAILED` blocked; `PAID` allowed via `@MockitoBean`), concurrent status updates (`ACCEPT` vs `CANCEL`, double `ACCEPT`), and `order_status_history` audit integrity.
  - Ownership & role authorization across `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`, and unauthenticated callers.
  - Full Phase 1 regression suite + live `curl` verification + `/docs` OpenAPI check.
