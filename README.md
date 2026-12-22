# Tomato Live — Backend

Tomato Live is a high-reliability food delivery backend built to scale to **50,000 daily orders** in a single city.  
**Phase 1** establishes the core modular monolith, PostgreSQL schema governance via Flyway, stateless JWT authentication, BCrypt password hashing, role-based access control (RBAC), request validation, centralized error envelopes, OpenAPI/Swagger documentation, and Testcontainers integration coverage.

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
└── admin/        # AdminBootstrapRunner, AdminBootstrapService, AdminService, AdminController, DTOs
```

See [ARCHITECTURE.md](ARCHITECTURE.md) for component, ER, and authentication flow diagrams, plus future phase boundaries.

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

Flyway automatically runs `V1__initial_schema.sql` on startup and Hibernate verifies the schema (`ddl-auto: validate`).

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

### Register Customer
```bash
curl -X POST http://localhost:8080/api/auth/register \
  -H "Content-Type: application/json" \
  -d '{
    "name": "Test Customer",
    "email": "customer@example.com",
    "password": "StrongPassword123",
    "phone": "9876543210",
    "role": "CUSTOMER"
  }'
```

### Login
```bash
curl -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{
    "email": "customer@example.com",
    "password": "StrongPassword123"
  }'
```

### Fetch Authenticated User Profile
```bash
curl http://localhost:8080/api/auth/me \
  -H "Authorization: Bearer <YOUR_JWT_TOKEN>"
```

### Role-Protected Endpoints
- `GET /api/customers/me` — `CUSTOMER`
- `GET /api/restaurants/me`, `PUT /api/restaurants/me` — `RESTAURANT`
- `GET /api/riders/me`, `PUT /api/riders/me` — `RIDER`
- `GET /api/admin/users`, `PATCH /api/admin/users/{userId}/active` — `ADMIN`
- `GET /api/users/me`, `PATCH /api/users/me` — Any authenticated active role (cannot modify `role`)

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

- **Phase 1 (Complete):** Repository foundation, PostgreSQL + Flyway schema, JWT authentication, BCrypt, RBAC, Admin bootstrap, Jakarta validation, standard API envelopes, OpenAPI `/docs`, Docker setup, and unit/Testcontainers verification.
- **Planned (Phases 2–8):** Restaurant menus, order lifecycle, cart/checkout, real-time rider location tracking, concurrent dispatch engine, payment processing, Kafka/Redis eventing, WebSockets, and AI customer support.
