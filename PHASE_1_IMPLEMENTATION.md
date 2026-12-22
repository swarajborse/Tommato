# Phase 1 Implementation Report — Tomato Live Backend

## 1. Implemented Modules

All modules follow package-by-feature organization under `com.tomato`:

- `config/`:
  - `SecurityConfig`: Stateless Spring Security filter chain, BCrypt encoder, method-level security (`@EnableMethodSecurity`), public allowlist (`/api/auth/register`, `/api/auth/login`, `/docs`, `/v3/api-docs/**`, `/actuator/health`), role-gated URL prefixes (`/api/customers/**`, `/api/restaurants/**`, `/api/riders/**`, `/api/admin/**`).
  - `OpenApiConfig`: Springdoc OpenAPI 3 configuration at `/docs` and `/v3/api-docs` with `bearerAuth` HTTP JWT scheme.
  - `JacksonConfig`: Enforces UTC serialization and ISO-8601 date formatting (`WRITE_DATES_AS_TIMESTAMPS = false`).
  - `StartupSecretsValidator`: Validates `JWT_SECRET` length (>= 32 bytes), positive `JWT_EXPIRATION`, and mandatory non-placeholder secrets in `prod`.
- `common/`:
  - `ApiResponse<T>`, `ApiError`, `FieldErrorDetail`, `ErrorCode`
  - `GlobalExceptionHandler` (`@RestControllerAdvice` covering custom `TomatoException`s, validation errors, auth/access errors, malformed payloads, 404s, data integrity conflicts, and sanitized 500s)
  - Custom Jakarta validators: `@StrongPassword`, `@ValidPhoneNumber`
- `security/`:
  - `JwtProperties`, `JwtClaims`, `JwtService` (JJWT `0.12.7` HS256)
  - `JwtAuthenticationFilter`, `UserPrincipal`, `CustomUserDetailsService`
  - `RestAuthenticationEntryPoint` (`401`), `RestAccessDeniedHandler` (`403`)
  - `AuthController`, `AuthService`, `RegisterRequest`, `LoginRequest`, `AuthResponse`
- `user/`: `User` entity, `Role` enum (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), `UserRepository`, `UserService`, `UserController`, `UserResponse`, `UpdateUserProfileRequest`.
- `customer/`: `Customer` entity, `CustomerRepository`, `CustomerService`, `CustomerController`, `CustomerProfileResponse`.
- `restaurant/`: `Restaurant` entity, `RestaurantRepository`, `RestaurantService`, `RestaurantController`, `RestaurantProfileResponse`, `UpdateRestaurantProfileRequest`.
- `rider/`: `Rider` entity, `RiderRepository`, `RiderService`, `RiderController`, `RiderProfileResponse`, `UpdateRiderCapacityRequest`.
- `admin/`: `AdminBootstrapProperties`, `AdminBootstrapService`, `AdminBootstrapRunner`, `AdminService`, `AdminController`, `UpdateUserStatusRequest`.

---

## 2. Database Schema (`V1__initial_schema.sql`)

Flyway manages all tables in PostgreSQL with `ddl-auto: validate`:
- `users`: `id` (UUID PK), `name`, `email` (unique + case-insensitive unique index on `LOWER(email)`), `password_hash`, `role` (`CHECK` constraint across the 4 roles), `phone` (`CHECK` required for non-admin roles), `active`, `created_at` (`TIMESTAMPTZ`), `updated_at` (`TIMESTAMPTZ`), index on `(role, active)`.
- `customers`: `id` (UUID PK), `user_id` (unique FK -> `users.id`), `created_at`.
- `restaurants`: `id` (UUID PK), `user_id` (unique FK -> `users.id`), `name`, `address`, `latitude` (`[-90, 90]` check), `longitude` (`[-180, 180]` check), coordinate-pair check, `active`, `created_at`, indexes on `active` and `(active, latitude, longitude)`.
- `riders`: `id` (UUID PK), `user_id` (unique FK -> `users.id`), `capacity` (`CHECK capacity > 0`), `active`, `created_at`, index on `(active, capacity)`.

---

## 3. Authentication & JWT Architecture

- **Registration (`POST /api/auth/register`):** Validates DTOs, rejects `ADMIN` role (`403`), normalizes email lowercase, checks case-insensitive email uniqueness (`409`), hashes password with BCrypt, persists `User` + role profile atomically (`@Transactional`), returns `UserResponse` (`passwordHash` never exposed).
- **Login (`POST /api/auth/login`):** Authenticates via Spring Security `AuthenticationManager`, rejects unknown/invalid credentials or inactive users with uniform `401`, returns signed HS256 JWT (`sub=userId`, `iss=tomato-live`, `email`, `role`, `iat`, `exp`) with `tokenType: "Bearer"` and expiration metadata.
- **Request Filter (`JwtAuthenticationFilter`):** Validates JWT signature, issuer, and expiration; loads live `UserPrincipal` from DB and rejects inactive users or mismatched role/email claims; never logs JWTs or passwords.
- **Admin Bootstrap (`AdminBootstrapRunner`):** Idempotently creates an `ADMIN` account when `ADMIN_EMAIL` and `ADMIN_PASSWORD` are provided; fails safely if `ADMIN_EMAIL` belongs to a non-admin account.

---

## 4. Security Decisions

- Public registration strictly excludes `ADMIN`.
- Profile update DTO (`UpdateUserProfileRequest`) contains only `name` and `phone`, preventing self-escalation of `role` or `active`.
- Stack traces, SQL errors, and binding details are disabled in `server.error.*` and caught cleanly by `GlobalExceptionHandler`.
- `RestAuthenticationEntryPoint` and `RestAccessDeniedHandler` write `401` and `403` errors using the same `ApiResponse` JSON schema as controllers.
- Production startup (`prod` profile) fails fast if `JWT_SECRET`, `DATABASE_PASSWORD`, `ADMIN_EMAIL`, or `ADMIN_PASSWORD` are missing or placeholder values.

---

## 5. Implemented API Endpoints

| Method | Path | Access | Description |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register `CUSTOMER`, `RESTAURANT`, or `RIDER` |
| `POST` | `/api/auth/login` | Public | Authenticate and obtain Bearer JWT |
| `GET` | `/api/auth/me` | Authenticated | Get currently authenticated user |
| `GET` | `/api/users/me` | Authenticated | Get own user profile |
| `PATCH` | `/api/users/me` | Authenticated | Update own `name` and `phone` |
| `GET` | `/api/customers/me` | `ROLE_CUSTOMER` | Get customer profile |
| `GET` | `/api/restaurants/me` | `ROLE_RESTAURANT` | Get restaurant profile |
| `PUT` | `/api/restaurants/me` | `ROLE_RESTAURANT` | Update restaurant name, address, coordinates |
| `GET` | `/api/riders/me` | `ROLE_RIDER` | Get rider profile |
| `PUT` | `/api/riders/me` | `ROLE_RIDER` | Update rider positive capacity |
| `GET` | `/api/admin/users` | `ROLE_ADMIN` | List all users safely |
| `PATCH` | `/api/admin/users/{userId}/active` | `ROLE_ADMIN` | Activate/deactivate a user account |
| `GET` | `/docs`, `/v3/api-docs` | Public | Swagger UI & OpenAPI 3 specification |
| `GET` | `/actuator/health` | Public | Liveness/readiness & PostgreSQL health probe |

---

## 6. Tests Executed & Actual Results

### Automated Test Suite (`.\mvnw.cmd -B verify`)
- **Unit Tests (Surefire):** **20 / 20 passed** (0 failures, 0 errors, 0 skipped)
  - `AdminBootstrapServiceTest`: 4/4
  - `ApiResponseTest`: 2/2
  - `ValidatorsTest`: 2/2
  - `StartupSecretsValidatorTest`: 3/3
  - `AuthServiceTest`: 5/5
  - `JwtServiceTest`: 4/4
- **Integration Tests (Failsafe + Testcontainers `postgres:16-alpine`):** **18 / 18 passed** (0 failures, 0 errors, 0 skipped)
  - `FlywayFoundationIT`: 6/6 (Flyway v1 execution, case-insensitive unique email, FKs, restaurant coords check, rider positive capacity check, UTC timestamps)
  - `JpaPersistenceIT`: 2/2 (JPA entities/repositories, unique user FK)
  - `AuthenticationIT`: 3/3 (customer/restaurant/rider registration, BCrypt hash verification, duplicate email 409, public ADMIN rejection 403, login 200/401, `/api/auth/me` valid/missing/invalid/expired JWT, inactive user rejection, Admin bootstrap login)
  - `RoleAuthorizationIT`: 3/3 (all 4 roles authorized on own endpoints, cross-role 403 rejections, unauthenticated 401 rejections, non-modifiable role on `PATCH /api/users/me`, restaurant/rider profile updates)
  - `ValidationAndErrorHandlingIT`: 2/2 (invalid email, blank name, weak password, invalid phone, invalid coordinates, invalid capacity, missing fields, malformed JSON, 404 standard error envelope)
  - `OpenApiAndSwaggerIT`: 2/2 (`/v3/api-docs`, `/docs` -> `/swagger-ui/index.html`, `/actuator/health`)

### Live Application Verification
Verified packaged JAR (`tomato-live-0.1.0-SNAPSHOT.jar`) connected to live PostgreSQL 16 (`docker compose up -d postgres`):
- Flyway applied `V1__initial_schema.sql` cleanly; `AdminBootstrapService` created the configured `ADMIN` user.
- Verified `GET /actuator/health` (`200`), `POST /api/auth/register` (`201`, `403`, `409`, `400`), `POST /api/auth/login` (`200`), `GET /api/auth/me` (`200` valid JWT, `401` invalid JWT), `GET /api/customers/me` (`200`), cross-role `GET /api/admin/users` (`403` as customer, `200` as admin), `GET /docs` (`200`), and `GET /v3/api-docs` (`200`).
- Verified 0 password/secret/JWT leaks in application logs.

---

## 7. Known Issues & Limitations

- **Token Revocation / Logout:** Phase 1 uses stateless JWTs without Redis/token blocklist (intentional per Phase 1 scope). Deactivating a user (`active = false`) revokes access immediately because `JwtAuthenticationFilter` validates user status against PostgreSQL; individual token logout before expiry will be layered in later with Redis if needed.
- **Docker Engine Compatibility Note:** On hosts running Docker Engine 29.x, Testcontainers `1.21.3` requires `api.version=1.44` (configured in `src/test/resources/docker-java.properties`).
- **Host Port Note:** On development machines where native PostgreSQL already binds port `5432`, set `POSTGRES_PORT=5433` in `.env` when starting Docker Compose PostgreSQL.
