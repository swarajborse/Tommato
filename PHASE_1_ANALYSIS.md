# Phase 1 Repository Analysis — Tomato Live Backend

## 1. Existing Project Structure

Repository inspected: `https://github.com/swarajborse/Tommato` (cloned locally into `e:\TTomato`).

At initial inspection, the repository was **completely empty**:
- Default branch: `main`
- Commit history: `0` commits (empty Git repository, `size: 0`)
- Tracked files: None (no `pom.xml`, no `README.md`, no source files, no database migrations, no Docker or environment configuration files)

```text
e:\TTomato\
└── .git/   (empty repository initialized on branch main, remote origin -> https://github.com/swarajborse/Tommato.git)
```

---

## 2. Current Implementation Status

| Component | Status | Notes |
|---|---|---|
| Build & Dependency Management | Not initialized | No `pom.xml` or Maven Wrapper |
| Spring Boot Application | Not initialized | No `TomatoApplication` or configuration files |
| Database & Migrations | Not initialized | No PostgreSQL setup or Flyway migrations |
| Authentication & Security | Not initialized | No Spring Security, JWT, or BCrypt setup |
| Domain Modules (`user`, `customer`, `restaurant`, `rider`, `admin`) | Not initialized | Greenfield Phase 1 implementation required |
| Validation & Error Handling | Not initialized | No standard API envelope or `@RestControllerAdvice` |
| API Documentation | Not initialized | No Springdoc OpenAPI / Swagger configuration |
| Containerization | Not initialized | No `Dockerfile` or `docker-compose.yml` |
| Automated Tests | Not initialized | No unit or Testcontainers integration tests |

---

## 3. Identified Issues & Environment Observations

Because this is a greenfield repository, there are no legacy bugs or broken code to refactor. However, several foundational gaps and local environment constraints must be addressed in Phase 1:

1. **Missing Build & Runtime Baseline**: No Java 21 / Spring Boot 3.x build descriptor exists. Adding a Maven Wrapper (`mvnw` / `mvnw.cmd`) is important because `mvn` is not present on the default system `PATH` (only referenced via `MAVEN_HOME`).
2. **Database Schema Governance**: Without Flyway migrations and `ddl-auto: validate`, Hibernate schema generation risks drifting from PostgreSQL constraints in production.
3. **Host Port Contention Risk**: A native PostgreSQL 18 Windows service (`postgresql-x64-18`) is active on port `5432` on the development host. Docker Compose port mapping should be configurable (`POSTGRES_PORT`, defaulting cleanly or avoiding unintended collision during local verification).
4. **Secret Management & Production Safety**: Environment variables (`JWT_SECRET`, database credentials, `ADMIN_EMAIL`, `ADMIN_PASSWORD`) must never be committed or fall back to weak defaults in production.
5. **Scale-Ready Core Foundations**: Tomato Live must scale to 50,000 daily orders, 100+ concurrent riders, and 300 simultaneous dispatch requests. Phase 1 must establish UUID primary keys, UTC timestamps, stateless JWT authentication, and clean transaction boundaries without premature Kafka/Redis/WebSocket complexity.

---

## 4. Proposed Architecture

Phase 1 will implement a **modular monolith** under `com.tomato` using package-by-feature organization:

```text
com.tomato
├── TomatoApplication.java
├── config/          # SecurityConfig, OpenApiConfig, JacksonConfig, startup property validation
├── common/          # ApiResponse, ApiError, GlobalExceptionHandler, custom exceptions, validators, enums
├── security/        # jwt (JwtService, JwtProperties), filter (JwtAuthenticationFilter), authentication (AuthController, AuthService, UserPrincipal, CustomUserDetailsService, entry point & access denied handlers)
├── user/            # User entity, Role enum, UserRepository, UserService, UserController, user DTOs
├── customer/        # Customer entity, CustomerRepository, CustomerService, CustomerController, DTOs
├── restaurant/      # Restaurant entity, RestaurantRepository, RestaurantService, RestaurantController, DTOs
├── rider/           # Rider entity, RiderRepository, RiderService, RiderController, DTOs
└── admin/           # AdminBootstrapRunner, AdminService, AdminController, DTOs
```

### Key Architectural Principles
- **Strict Layering**: Controllers handle HTTP I/O only; services own business logic and `@Transactional` boundaries; repositories handle JPA persistence; entities are never serialized directly in API responses.
- **Stateless Security**: Spring Security with `SessionCreationPolicy.STATELESS`, BCrypt password hashing, HMAC-SHA JWT tokens, and active-user verification on both login and JWT authentication.
- **Schema Source of Truth**: Flyway (`V1__initial_schema.sql`) owns all tables, foreign keys, unique constraints, check constraints, and indexes; Hibernate runs with `ddl-auto: validate`.
- **Uniform API Contract**: Every success and error response (including 401/403 from Spring Security filters and validation errors) uses `ApiResponse<T>` with UTC ISO-8601 timestamps.

---

## 5. Implementation Plan (3 Commits)

1. **Commit 1 — `chore: initialize Tomato Live backend foundation`**
   - Initialize Maven (`pom.xml` with Java 21, Spring Boot 3.5.7, Security, Data JPA, PostgreSQL, Flyway, Validation, JJWT, Springdoc OpenAPI, Actuator, Testcontainers) and Maven Wrapper.
   - Add `.gitignore`, `.env.example`, `Dockerfile`, `docker-compose.yml`, and profile configurations (`application.yml`, `application-local.yml`, `application-prod.yml`).
   - Create `TomatoApplication`, `JacksonConfig`, core `common/` response & exception types, `V1__initial_schema.sql`, and database migration integration verification.

2. **Commit 2 — `feat: implement JWT authentication and role-based security`**
   - Implement `User`, `Role`, `Customer`, `Restaurant`, `Rider` entities, repositories, and services.
   - Implement `JwtService`, `JwtAuthenticationFilter`, `CustomUserDetailsService`, `RestAuthenticationEntryPoint`, `RestAccessDeniedHandler`, and `SecurityConfig`.
   - Implement `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me`, role-protected resource endpoints, and environment-driven `AdminBootstrapRunner`.
   - Verify compilation and authentication/repository tests.

3. **Commit 3 — `test: add API validation, security tests and documentation`**
   - Harden Jakarta Bean Validation (`@StrongPassword`, `@ValidPhoneNumber`, coordinate bounds, positive rider capacity, non-modifiable user roles) and `GlobalExceptionHandler`.
   - Configure Springdoc OpenAPI at `/docs` and `/v3/api-docs` with JWT Bearer security scheme.
   - Add comprehensive unit and Testcontainers integration tests covering registration, authentication, RBAC authorization, validation, database constraints, API envelopes, and Swagger endpoints.
   - Write `README.md`, `ARCHITECTURE.md`, and `PHASE_1_IMPLEMENTATION.md`, perform live HTTP verification and Git secret audit, and push to `origin/main`.

---

## 6. Potential Security Concerns & Mitigations

| Concern | Mitigation in Phase 1 |
|---|---|
| Privilege escalation via public registration (`role: "ADMIN"`) | Reject `ADMIN` role on `POST /api/auth/register` (`403 Forbidden`); allow `ADMIN` creation only through environment-based `AdminBootstrapRunner`. |
| Role tampering via profile update payloads | Profile update DTOs exclude `role`, `id`, and `active`; service layer updates only explicit editable fields. |
| Weak or hardcoded JWT secrets in production | Enforce minimum 256-bit secret validation at startup; prohibit insecure default `JWT_SECRET` in `application.yml` and `application-prod.yml`. |
| Deactivated users continuing to access APIs with existing tokens | `JwtAuthenticationFilter` checks user existence and `active == true` via `CustomUserDetailsService` on every authenticated request. |
| Account enumeration & sensitive info leakage | Return uniform `401 Unauthorized` message for invalid credentials; disable stack traces and internal DB error messages in `GlobalExceptionHandler`; never log passwords or JWTs. |
| Secret leakage in Git | Exclude `.env` in `.gitignore`, provide placeholder-only `.env.example`, and audit working tree and commit history before `git push`. |
