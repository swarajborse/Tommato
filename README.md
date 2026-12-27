# Tomato Live

A food delivery backend built with **Java 21, Spring Boot 3.5.7, PostgreSQL 16 (Flyway `V1`–`V5`), and Redis 7**. Designed as a clean package-by-feature modular monolith covering JWT RBAC authentication, idempotent orders, HMAC-SHA256 payment webhooks, Redis GEO rider tracking with 60s offline detection, transactional-outbox async dispatch, real-time SSE order tracking with Haversine ETA, grounded AI support, and an HTTP load simulator.

> **Evaluator Quick Notes (Read First)**
> 1. **Response Envelope:** All non-SSE JSON endpoints return `{ "success": true, "data": { ... }, "timestamp": "..." }` (`data.id`, `data.status`, `data.total`, `data.offers[]`, `data.{riders,restaurants,customers}`). Errors use `{ "success": false, "error": { "code", "message", "details", "timestamp", "path" } }`. See [docs/FINAL_API_COMPATIBILITY.md](docs/FINAL_API_COMPATIBILITY.md).
> 2. **Payment Precondition:** Call `POST /api/payments/initiate` **before** sending a signed `payment.succeeded` webhook to `POST /api/payments/webhook` (`404` if no `PENDING` payment exists).
> 3. **Evaluation Hook:** `POST /api/eval/actors` is disabled (`404`) unless `EVAL_ENABLED=true`.
> 4. **Deployment Status:** **FULLY DEPLOYED PUBLICLY** — React frontend on **Vercel** (`https://tomato-live-smoky-two.vercel.app`), Spring Boot + PostgreSQL 18.7 + Redis 7.4.12 on **Railway (`trial` / `$0` plan)** (`https://tomato-live-api-production-ca40bf90.up.railway.app`) with explicit CORS allowlist & verified cross-origin JWT + SSE. See [docs/DEPLOYMENT_CHECKLIST.md](docs/DEPLOYMENT_CHECKLIST.md).

---

## Architecture

`Client → Order API → PostgreSQL transactional outbox → asynchronous dispatch worker → Redis GEO → PostgreSQL offer/capacity management → SSE tracking gateway`

```mermaid
flowchart LR
    Client["Customer / Restaurant / Rider / Eval"] --> API["Spring Boot 3.5.7 API (JWT + RBAC)"]
    PayGW["Payment Provider Webhook (HMAC-SHA256)"] --> API

    API --> Order["Order & Payment Modules"]
    API --> Rider["Rider Location Module"]
    API --> Support["AI Support & Delay Analysis"]
    API --> Eval["Eval Actors (EVAL_ENABLED)"]

    Order --> PG[("PostgreSQL 16 (Flyway V1-V5)")]
    Order --> Outbox["Transactional Outbox (SKIP LOCKED)"]
    Rider --> Redis[("Redis 7 (GEO / ZSET / HASH Lua)")]

    Outbox --> Worker["Async Dispatch Worker (@Async AFTER_COMMIT)"]
    Worker --> Redis
    Worker --> PG
    PG --> Offers["Offers & Locked Capacity"]
    Offers --> SSE["SSE Tracking Gateway (SseEmitter + Haversine ETA)"]
    Rider --> SSE
    SSE --> Client

    Support --> Order
    Support --> Redis
    Support --> Offers
```

Full component, ER, and state-machine diagrams: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Technology Stack

- **Runtime & Framework:** Java 21, Spring Boot 3.5.7 (Web, Security, Data JPA, Data Redis, Validation, Scheduling, Actuator)
- **Database & Migrations:** PostgreSQL 16, Flyway `11.7.2` (`V1`–`V5`), HikariCP (`max=20`)
- **Spatial & Heartbeat Store:** Redis 7, Lettuce `6.6.0.RELEASE` (`GEOADD`, `GEOSEARCH`, `ZSET`, `HASH`, atomic Lua)
- **Security:** Spring Security, JJWT `0.12.7` (HS256), BCrypt, constant-time `HmacSHA256` webhooks
- **Docs & Observability:** Springdoc OpenAPI `2.8.13` (`/docs`, `/v3/api-docs`), Micrometer Actuator
- **Testing & Tooling:** JUnit 5, Mockito, Testcontainers (PostgreSQL 16 + Redis 7), Python 3 stdlib simulator & webhook signer

---

## Main Features

- **Auth & RBAC:** Stateless HS256 JWTs, BCrypt hashing, `CUSTOMER`/`RESTAURANT`/`RIDER`/`ADMIN` role enforcement, env-driven admin bootstrap (`ADMIN_EMAIL`/`ADMIN_PASSWORD`).
- **Orders & Idempotency:** Server-authoritative `BigDecimal` pricing, SHA-256 `Idempotency-Key` protection (`409` on payload mismatch), row-locked state machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, policy-governed `CANCELLED`).
- **Payments & Replay Protection:** `POST /api/payments/initiate` + raw-body HMAC-SHA256 `POST /api/payments/webhook` with `±300s` timestamp tolerance, durable event-ID uniqueness, `200 duplicate:true` for legitimate retries, `409` on payload conflict or double settlement.
- **Rider Tracking & Offline Detection:** Atomic Redis Lua `GEOADD`/`ZADD`/`HSET` with zero PostgreSQL write per steady-state 5s ping, `503` on Redis outage (no stale DB fallback), clock-driven 60s background eviction.
- **Async Dispatch & Concurrency Safety:** Transactional outbox + `AFTER_COMMIT` `@Async` wakeup + `FOR UPDATE SKIP LOCKED` recovery, 30s offer timeout cascade, partial unique indexes (`one PENDING` / `one ACCEPTED` per order), strict lock order (`orders -> dispatch_workflows -> dispatch_offers -> riders`), `CHECK (assigned_order_count <= capacity)`, idempotent `capacity_released`.
- **Bonus — Order Batching & Batch-Aware ETA:** `OrderBatchCompatibilityEvaluator` caps every rider at **2 active orders** regardless of higher configured `capacity`, enforcing pickup proximity (`<= 1.5 km`) and delivery proximity (`<= 3.0 km`) atomically under the held `riders` row lock during both offer creation and acceptance. `EtaCalculationService` computes deterministic multi-stop ETAs for SSE tracking and AI support `EtaTool`.
- **Bonus — Surge-Aware Assignment (Opt-In):** `SurgeAssignmentStrategy` (`DISPATCH_SURGE_ENABLED=false` default) compares local unassigned `READY` orders to fresh `AVAILABLE` riders, expanding search radius (`max 1.5×`) and balancing load (`+0.75 km` effective penalty per active assigned order) when demand/supply `>= 1.5`. Preserves exact nearest-distance ordering when disabled or below threshold, falls back safely on error, and never changes customer pricing.
- **Bonus — Distributed Redis Rate Limiting:** Atomic Lua fixed-window rate limiter (`INCR` + `EXPIRE` + `TTL < 0` guard) in `RedisRateLimiter` covering `login`, `register`, `orders`, `rider location`, `payment webhook`, `support`, and `eval` (skipped when `EVAL_ENABLED=false` so HTTP `404` is preserved). Fails open on transient Redis errors (`support_ask` falls back to in-memory `SupportRateLimiter`), emits `Retry-After` / `X-RateLimit-Limit` / `X-RateLimit-Remaining` (exposed via CORS), and ignores `X-Forwarded-For` unless `RATE_LIMIT_TRUST_FORWARDED_HEADERS=true`.
- **Real-Time SSE & ETA:** `GET /api/orders/{id}/track` (`text/event-stream`), pre-stream JSON auth errors, after-commit events (`snapshot`, `order_status`, `rider_assigned`, `rider_location`, `eta_update`, `order_delivered`, `order_cancelled`, `heartbeat`), stage-aware Haversine ETA, bounded single-instance emitter/sequence/dedup caches.
- **Grounded AI Support & Delay Analysis:** `POST /api/support/ask` over 5 service-backed tools (zero direct repo access), regex `SupportGroundingGuard`, prompt-injection bypass, per-user rate limit (`429`), optional `OpenAiCompatibleLlmClient` with `DETERMINISTIC_FALLBACK`, and admin `GET /api/admin/orders/{id}/delay-analysis`.
- **Evaluation Harness & Simulator:** Feature-flagged `POST /api/eval/actors` (`EVAL_ENABLED=false` default) + standalone Python 3 simulator (`tools/simulator/simulate.py`) and raw-body signer (`tools/simulator/sign_webhook.py`).
- **Web Frontend (`frontend/`):** Responsive React 19 + TypeScript + Vite 6 + Tailwind CSS 4 + Leaflet/OpenStreetMap SaaS dashboards for Customer, Restaurant, Rider, and Admin roles with Live API mode (via Vite proxy / `VITE_API_BASE_URL`) and clearly labeled Demo Mode.

---

## Local Setup & Docker Compose

### Prerequisites
- Java 21 (or Docker Desktop for containerized run)
- Docker & Docker Compose (required for PostgreSQL 16, Redis 7, and Testcontainers integration tests)
- Python 3.10+ (for simulator & cross-platform webhook signer; stdlib only)

### 1. Configure Environment Variables
Copy `.env.example` to `.env` (never commit `.env`):
```bash
cp .env.example .env
```

Key environment variables (full list in [.env.example](.env.example)):

| Variable | Required? | Default | Purpose |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | No | `prod` (Compose) / `local` | Profile (`prod` enforces strict non-placeholder secrets) |
| `POSTGRES_PASSWORD` | **Yes** | — | PostgreSQL password |
| `DATABASE_URL` / `DATABASE_USERNAME` / `DATABASE_PASSWORD` | **Yes** (non-Compose) | Compose wired | JDBC connection settings |
| `JWT_SECRET` | **Yes** | — | HS256 secret (`>= 32` UTF-8 bytes) |
| `JWT_EXPIRATION` | No | `3600000` | JWT TTL in ms |
| `PAYMENT_WEBHOOK_SECRET` | **Yes** | — | HMAC-SHA256 webhook signing secret |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | No | `300` | Timestamp replay window |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | **Yes in `prod`** | empty | Bootstrapped initial `ADMIN` account |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `HOST` in `prod` | `localhost` / `6379` | Redis 7 connection |
| `EVAL_ENABLED` | No | `false` | Enables `POST /api/eval/actors` (`404` when `false`) |
| `DISPATCH_OFFER_TIMEOUT_SECONDS` | No | `30` | Offer acceptance timeout |
| `DISPATCH_BATCHING_ENABLED` / `DISPATCH_BATCH_MAX_ORDERS` | No | `true` / `2` | Compatible order batching (hard max `2` active orders/rider) |
| `DISPATCH_BATCH_MAX_PICKUP_DISTANCE_KM` / `DELIVERY_DISTANCE_KM` | No | `1.5` / `3.0` | Batch pickup & drop-off Haversine compatibility limits |
| `DISPATCH_SURGE_ENABLED` / `DISPATCH_SURGE_THRESHOLD` | No | `false` / `1.5` | Opt-in demand/supply surge-aware assignment (no price changes) |
| `DISPATCH_SURGE_MAX_RADIUS_MULTIPLIER` / `LOAD_PENALTY_KM` | No | `1.5` / `0.75` | Surge radius expansion cap & per-assigned-order score penalty |
| `RATE_LIMIT_ENABLED` / `RATE_LIMIT_TRUST_FORWARDED_HEADERS` | No | `true` / `false` | Redis Lua fixed-window rate limits; rightmost-hop `X-Forwarded-For` only when trusted |
| `RIDER_OFFLINE_THRESHOLD_SECONDS` | No | `60` | Heartbeat expiry threshold |
| `AI_ENABLED` / `AI_API_KEY` / `AI_MODEL` | No | `false` | Optional OpenAI-compatible LLM (fallback active when `false`) |
| `CORS_ALLOWED_ORIGINS` | No | *(empty)* | Comma-separated explicit allowed origins (no wildcard `*`); set to frontend origin for cross-origin deployments |
| `SERVER_PORT` / `POSTGRES_PORT` / `REDIS_PORT` | No | `8080` / `5432` / `6379` | Host port mappings |

### 2. Start Full Stack with Docker Compose (`prod` profile)
```powershell
$env:POSTGRES_PASSWORD="<strong-db-password>"
$env:JWT_SECRET="<cryptographically-random-32+-byte-secret>"
$env:PAYMENT_WEBHOOK_SECRET="<webhook-secret>"
$env:ADMIN_EMAIL="admin@local.tomatolive.test"
$env:ADMIN_PASSWORD="<strong-admin-password>"
$env:EVAL_ENABLED="true"   # keep false outside controlled evaluation

docker compose up --build -d --wait
```
*(If host port `5432` or `8080` is occupied locally, set `POSTGRES_PORT=55432`, `REDIS_PORT=56379`, `SERVER_PORT=18080`.)*

### 3. Run Locally Against Containerized Postgres & Redis
```bash
docker compose up -d postgres redis
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```
On Windows PowerShell: `.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"`

### Database Migrations
Flyway runs automatically at startup (`validate-on-migrate: true`, Hibernate `ddl-auto: validate`) with additive migrations `V1__initial_schema.sql` through `V5__dispatch_engine.sql` under `src/main/resources/db/migration/`.

### API Documentation & Health URLs
- **Swagger UI:** `http://localhost:8080/docs` (click **Authorize** to supply a Bearer JWT)
- **OpenAPI JSON:** `http://localhost:8080/v3/api-docs` (`29` documented paths)
- **Health Check:** `http://localhost:8080/actuator/health`

---

## Quick API Usage

### Authentication
```bash
curl -X POST http://localhost:8080/api/auth/register -H "Content-Type: application/json" \
  -d '{"name":"Test Customer","email":"customer@example.com","password":"StrongPassword123","phone":"9876543210","role":"CUSTOMER"}'

curl -X POST http://localhost:8080/api/auth/login -H "Content-Type: application/json" \
  -d '{"email":"customer@example.com","password":"StrongPassword123"}'
```

### Bootstrap Evaluation Actors (`EVAL_ENABLED=true`)
```bash
curl -X POST http://localhost:8080/api/eval/actors -H "Content-Type: application/json" \
  -d '{"riders":100,"restaurants":10,"customers":300,"near":{"lat":19.8762,"lng":75.3433},"rider_capacity":2,"namespace":"eval"}'
```

### Order, Payment Initiation & Signed Webhook
```bash
curl -X POST http://localhost:8080/api/orders \
  -H "Authorization: Bearer <CUSTOMER_JWT>" -H "Idempotency-Key: ord-1" -H "Content-Type: application/json" \
  -d '{"restaurant_id":"<REST_ID>","items":[{"item_name":"Paneer Pizza","quantity":2,"unit_price":250.00}],"delivery_address":"Sample Street 1","delivery_latitude":19.885,"delivery_longitude":75.355}'

curl -X POST http://localhost:8080/api/payments/initiate \
  -H "Authorization: Bearer <CUSTOMER_JWT>" -H "Content-Type: application/json" \
  -d '{"order_id":"<ORDER_ID>"}'

# Cross-platform raw-body HMAC-SHA256 signer (Python 3 stdlib):
PAYMENT_WEBHOOK_SECRET="<SECRET>" python tools/simulator/sign_webhook.py payload.json http://localhost:8080/api/payments/webhook
```
*(Bash equivalent: `scripts/sign-webhook.sh`. Format: `X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256 of '<t>.<rawBody>'>`.)*

### Tracking SSE & AI Support
```bash
curl -N http://localhost:8080/api/orders/<ORDER_ID>/track \
  -H "Authorization: Bearer <CUSTOMER_JWT>" -H "Accept: text/event-stream"

curl -X POST http://localhost:8080/api/support/ask \
  -H "Authorization: Bearer <CUSTOMER_JWT>" -H "Content-Type: application/json" \
  -d '{"order_id":"<ORDER_ID>","question":"Where is my order?"}'
```
*(Standard browser `EventSource` cannot send `Authorization` headers; use a `fetch()` `ReadableStream` reader instead of query-param JWTs.)*

---

## Simulator & Test Commands

### Run Automated Tests
```bash
./mvnw test            # Fast unit tests only
./mvnw -B clean verify # Full suite: unit + PostgreSQL 16 & Redis 7 Testcontainers ITs
```

### Run Exact 300-Order Load Simulator
```powershell
$env:PAYMENT_WEBHOOK_SECRET = "<your-webhook-secret>"
python tools/simulator/simulate.py --base-url http://localhost:8080 --riders 100 --restaurants 10 --customers 300 --orders 300 --rider-capacity 2 --location-interval 5 --duration 120 --concurrency 16 --seed 42
```
See [docs/SIMULATOR.md](docs/SIMULATOR.md).

---

## Frontend Dashboard (`frontend/`)

A separate **React 19 + TypeScript + Vite + Tailwind CSS 4 + React Router 7 + Axios + Leaflet/OpenStreetMap** frontend lives under [`frontend/`](frontend/) with zero modifications to backend code:

```text
frontend/src/
  components/   # Reusable UI, OrderTimeline, LiveDeliveryMap (DOM-safe popups), SupportChatPanel
  pages/        # Login, Customer, Restaurant, Rider, and Admin dashboards
  layouts/      # Responsive DashboardLayout (collapsible sidebar, topbar, Live/Demo badges)
  services/     # Centralized Axios client, auth/order/rider/support/admin, fetch() SSE, demoStore
  hooks/        # useOrderTracking (SSE + Demo), useTrackedOrders
  types/        # Exact mirrors of backend ApiResponse<T> and Java DTOs/enums
  context/      # AuthContext (sessionStorage JWT), ToastContext
  utils/        # Formatters, role state-machine guards, storage helpers
```

### Setup & Run
```bash
cd frontend
npm install
cp .env.example .env.local
npm run dev    # http://localhost:5173
```
- **Local backend:** keep `VITE_API_BASE_URL=` empty and `VITE_API_PROXY_TARGET=http://localhost:8080`.
- **Railway backend:** keep `VITE_API_BASE_URL=` empty and set `VITE_API_PROXY_TARGET=https://tomato-live-api-production-ca40bf90.up.railway.app`.
- **Production build:** `npm run typecheck && npm run build` (outputs static `frontend/dist/`). Serve behind a same-origin reverse proxy routing `/api/*` → backend (SSE buffering disabled), or enable explicit CORS on the backend for separate-origin hosting.

### Demo Mode vs Live Mode
| Aspect | Live Mode (`Live API` badge) | Demo Mode (`DEMO MODE — Mock Data` banner) |
|---|---|---|
| Data source | Real Spring Boot REST & SSE APIs (`VITE_API_BASE_URL` / Vite proxy) | In-memory `demoStore.ts` mock dataset (zero backend calls) |
| Auth | Real HS256 JWT stored in `sessionStorage` only | Simulated role switcher (`Customer`/`Restaurant`/`Rider`/`Admin`) |
| Order discovery | Created & UUID-looked-up orders saved in `localStorage` (`GET /api/orders/:id`) | Pre-seeded orders across all lifecycle states |
| Payments | `POST /api/payments/initiate` (`PENDING`); settled via signed backend webhook | Simulated instant settlement clearly labeled mock |
| Maps & Support | Live Redis GEO / SSE stream & `POST /api/support/ask` | Simulated GPS movement & mock grounded replies |

Full frontend docs: [frontend/README.md](frontend/README.md).

---

## Screenshots

Captured directly from the production frontend build (`frontend/dist`, Demo Mode mock data clearly badged) and the live Railway Swagger UI:

| Login & Demo Mode Switcher | Customer Dashboard (Live Map, Timeline & ETA) |
|---|---|
| ![Login Page](docs/screenshots/login.png) | ![Customer Dashboard](docs/screenshots/customer-dashboard.png) |

| Restaurant Dashboard (State-Guarded Actions) | Rider Dashboard (Offers, GPS Sim & Map) |
|---|---|
| ![Restaurant Dashboard](docs/screenshots/restaurant-dashboard.png) | ![Rider Dashboard](docs/screenshots/rider-dashboard.png) |

| Admin Operations Overview | Admin Nearby Riders (Redis GEO Map) |
|---|---|
| ![Admin Dashboard](docs/screenshots/admin-dashboard.png) | ![Admin Riders GEO Map](docs/screenshots/admin-riders-map.png) |

| Live Railway OpenAPI / Swagger UI (`/docs`) |
|---|
| ![Swagger UI](docs/screenshots/swagger-ui.png) |

---

## Test Results & Measured Local Simulation

### Automated Backend Test Suite (`./mvnw -B verify`)
- **Unit tests (Surefire):** **`105 / 105` passed** (`0` failures, `0` errors, `0` skipped)
- **Integration / Concurrency / E2E tests (Failsafe, PostgreSQL 16 + Redis 7 Testcontainers):** **`83 / 83` passed** (`0` failures, `0` errors, `0` skipped)
- **Total:** **`188 / 188` passed** *(includes `RedisRateLimiterTest`, `ClientIpResolverTest`, `DistributedRateLimitIT`, `DistributedRateLimitEvalDisabledIT`, `OrderBatchCompatibilityEvaluatorTest`, `OrderBatchingIT`, `SurgeAssignmentStrategyTest`, and `DispatchSurgeAssignmentIT`)*

*(Note: Bonus features are deployed and verified live on Railway (`d0435e8f-2054-408e-b383-f5f89223e241`, commit `f756af0`). Latest 300-order local sim below ran on the updated code with `300/300` delivered and `0` PG invariant violations; `32/1,700` extra simulator GPS pings hit HTTP `429` from the new `30/60s` per-rider rate limit because `simulate.py` adds 2 extra pings per delivered order on top of the 5s loop.)*

### Load Simulations (Local Single-Instance Docker Compose)

Verified on local single-instance `prod`-profile Docker Compose (`PostgreSQL 16.16`, `Redis 7.4.11`, `Java 21.0.13.1`, Docker VM `12` CPUs / `~3.69 GiB` RAM):

| Run | Report | Orders (C/D/F/P) | Duration | HTTP Reqs / Error | GPS Pings / Error | Latency (p50/p95/p99) | PG Invariants |
|---|---|---:|---:|---:|---:|---:|---|
| Post-bonus (300-order) | [sim_report_20261227_082251.md](reports/sim_report_20261227_082251.md) | `300/300/0/0` | `53.88 s` | `8,933 / 0.36%` (`32`×`429`) | `1,668 / 32` | `89.20 / 383.54 / 577.37 ms` | `0` dupes, `0` cap violations, `0` double pay, `0` nonzero riders |
| Phase 11 (exact eval) | [sim_report_20261226_112340.md](reports/sim_report_20261226_112340.md) | `300/300/0/0` | `80.56 s` | `11,259 / 0.00%` | `2,200 / 0` | `59.71 / 477.96 / 774.69 ms` | `0` dupes, `0` cap violations, `0` double pay |
| Phase 10 (baseline) | [sim_report_20261226_110841.md](reports/sim_report_20261226_110841.md) | `200/200/0/0` | `54.28 s` | `7,435 / 0.00%` | `1,500 / 0` | `82.02 / 527.62 / 749.14 ms` | `0` dupes, `0` cap violations |

Phase 11 dispatch latencies: `READY` HTTP p50/p95/p99 = `263.36 / 551.99 / 776.29 ms`; `READY -> first offer` = `2070.5 / 4172.0 / 4719.47 ms`; `READY -> assignment` = `2789.0 / 32518.35 / 34035.37 ms` (tail reflects real 30s offer timeout cascades).

### Production Verification — Railway Deploy `d0435e8f` (Commit `f756af0`, `2026-12-27`)
Verified against `https://tomato-live-api-production-ca40bf90.up.railway.app` (`ams`, `0.5 GB` RAM / `1 vCPU`, isolated `@eval.tomatolive.internal` test zones, zero `5xx` responses in RailQL `http_status>=500`, zero app errors in `logs{level=error}`):

- **Core Smoke Tests:** `GET /actuator/health` (`200 UP`), `GET /docs` (`200`), `GET /v3/api-docs` (`200`, `29` paths), `POST /api/eval/actors` (`200`, `X-RateLimit-Limit: 20/19`), unauth `/api/auth/me` (`401`), `/api/auth/me` for `CUSTOMER`/`RESTAURANT`/`RIDER` (`200`), RBAC `403` denials (`/api/admin/users`, rider offers), `POST /api/orders` + idempotent replay (`201`/`201`) + mismatch (`409`), webhook HMAC invalid (`401`) / valid (`200`, `RL=600`) / duplicate (`200 duplicate:true`), `ACCEPTED`/`READY` (`200`), offer accept (`200`) / duplicate (`409`), GPS ping (`200`, `RL=30/29`), SSE `GET /api/orders/{id}/track` (`200 text/event-stream`), and grounded `POST /api/support/ask` (`200`, `RL=30`). *(Live `ADMIN` login skipped to avoid reading plaintext `ADMIN_PASSWORD` into tool context; `ADMIN` flow verified locally and in Phase 14.)*
- **Order Batching (Live):** Compatible Order 2 offered and accepted onto the same rider (`2` active orders); batch-aware SSE ETA differentiated closer vs. farther drop-off (`o1 = 0.78 km / 5 min`, `o2 = 1.67 km / 8 min`); 3rd compatible order blocked at hard cap `2` despite `rider_capacity=4`; incompatible delivery (`~5.0 km > 3.0 km`) NOT batched; after both deliveries released capacity, Order 3 dispatched cleanly.
- **Surge-Aware Assignment (Live, `DISPATCH_SURGE_ENABLED=true`):** With `demand=2` and `supply=0` inside base `5.0 km`, surge expanded `GEOSEARCH` up to `7.5 km` and delivered offer `6fee66e0-4468-4ef5-a5c4-654729371ab9` to a rider at `~6.0 km`; customer order totals stayed unchanged (`240.00`). Demand-query failure fallback is covered by unit test `SurgeAssignmentStrategyTest.fallsBackToBaselineWhenDemandQueryFails`.
- **Distributed Rate Limiting (Live, Redis 7 Lua):** Atomic `X-RateLimit-Limit` / `X-RateLimit-Remaining` headers confirmed across `eval/actors` (`20`), `orders` (`60`), `rider/location` (`30`), `payments/webhook` (`600`), `support/ask` (`30`), and `auth/register` (`10`). Live HTTP **`429`** verified on `POST /api/support/ask` call #31 (`Retry-After: 43`, `X-RateLimit-Limit: 30`, `X-RateLimit-Remaining: 0`, `TOO_MANY_REQUESTS`). `EVAL_ENABLED=false → 404` past rate limit is verified in Testcontainers IT (`DistributedRateLimitEvalDisabledIT`) while keeping production `EVAL_ENABLED=true`. *(Unauthenticated IP limiting keeps `RATE_LIMIT_TRUST_FORWARDED_HEADERS=false`; behind Railway's rotating proxy pool, `remoteAddr` varies per hop—enable only after confirming Railway's proxy hop count.)*
- **Infrastructure Preserved:** `Postgres` (`2672b883`, `500 MB` volume `612cb84d` intact — no destructive commands), `Redis` (`6c4c4bf7`, `128 MB` cap intact), and Vercel frontend (`https://tomato-live-smoky-two.vercel.app`, `HTTP 200`). Billing snapshot post-deploy: trial plan, `$0.16` used / `$0.28` projected, `$5.00` credits available.

### Phase 14 — Live Frontend-to-Railway Integration Audit ([docs/PHASE_14_LIVE_INTEGRATION_AUDIT.md](docs/PHASE_14_LIVE_INTEGRATION_AUDIT.md))
- **Live HTTP/SSE checks against Railway (`run=48d52f`, all 4 roles, zero Demo Mode):** **`46 PASS` / `0 FAIL` / `0 BLOCKED`** (auth, RBAC `401/403`, idempotency `201/409`, payment initiate + HMAC webhook, restaurant `ACCEPTED/READY`, rider online/GPS ping/offer/accept + duplicate `409`, live SSE `snapshot`/`rider_location`/`eta_update`, AI support `DETERMINISTIC_FALLBACK`, pickup/delivery + capacity release, Admin users/nearby/location/eligibility/dispatch/delay-analysis/active toggle).
- **Frontend build:** `npm run typecheck` **PASS (`0` errors)** · `npm run build` **PASS (`3.19s`, `JS 611.70 kB` / `187.12 kB` gzip)**.
- **Live Chrome QA (Customer & Rider, `390px`/`768px`/`1280px`):** `0` unexpected console/HTTP errors, `0` React warnings (`1` expected `404` on intentional invalid restaurant UUID test).

> **Scope Disclaimer:** These single-instance local measurements verify functional correctness and concurrency safety under controlled load; they do **not** prove sustained `50,000` orders/day peak multi-replica production capacity.

---

## Documentation Index

- **Submission & Audits:** [Final Submission Report](docs/FINAL_SUBMISSION_REPORT.md) · [Final API Compatibility](docs/FINAL_API_COMPATIBILITY.md) · [Final Security Audit](docs/FINAL_SECURITY_AUDIT.md) · [Challenge Requirements Matrix](docs/CHALLENGE_REQUIREMENTS.md) · [Webhook Replay Security](docs/WEBHOOK_REPLAY_SECURITY.md)
- **Architecture & Ops:** [Architecture](docs/ARCHITECTURE.md) · [Deployment Checklist](docs/DEPLOYMENT_CHECKLIST.md) · [Simulator Guide](docs/SIMULATOR.md) · [Dispatch Walkthrough](docs/DISPATCH_WALKTHROUGH.md)
- **Interviews & Demo:** [Interview Preparation (20 Q&As)](docs/INTERVIEW_PREPARATION.md) · [5-Minute Demo Script](docs/DEMO_SCRIPT.md)
- **Phase Reports:** [Phase 1](PHASE_1_IMPLEMENTATION.md) · [Phase 2](PHASE_2_IMPLEMENTATION.md) · [Phase 3](PHASE_3_IMPLEMENTATION.md) · [Phase 4](docs/PHASE_4_IMPLEMENTATION.md) · [Phase 5](docs/PHASE_5_IMPLEMENTATION.md) · [Phase 6](docs/PHASE_6_IMPLEMENTATION.md) · [Phase 7](docs/PHASE_7_IMPLEMENTATION.md) · [Phase 9 Audit](docs/PHASE_9_EVALUATOR_AUDIT.md) · [Phase 10 Verification](docs/PHASE_10_VERIFICATION.md) · [Phase 14 Live Integration Audit](docs/PHASE_14_LIVE_INTEGRATION_AUDIT.md)

---

## Feature Status

| Feature Area | Status | Evidence |
|---|---|---|
| JWT Auth & RBAC (`CUSTOMER`/`RESTAURANT`/`RIDER`/`ADMIN`) | **DONE** | Unit + ITs + live Railway + Vercel cross-origin QA |
| Orders, `BigDecimal` pricing & `Idempotency-Key` | **DONE** | Row-locked state machine, `201` replay / `409` mismatch verified |
| Mock Payment & HMAC-SHA256 Webhook Replay Protection | **DONE** | Constant-time raw-body check, `±300s` window, `200 duplicate:true`, `409` conflict |
| Redis GEO Rider Location & 60s Offline Detection | **DONE** | Atomic Lua `GEOADD`/`ZADD`/`HSET`, `503` on outage, `0` PG writes per steady ping |
| Async Outbox Dispatch & Concurrency Safety | **DONE** | `FOR UPDATE SKIP LOCKED`, 30s timeout cascade, partial unique indexes, `0` dupes / `0` cap violations |
| Real-Time SSE Tracking & Haversine ETA | **DONE** | Authenticated `fetch()` SSE cross-origin verified (`snapshot`, `rider_location`, `eta_update`) |
| Grounded AI Support & Admin Delay Analysis | **DONE (Fallback)** | 5 read-only tools + regex grounding guard (`DETERMINISTIC_FALLBACK` when `AI_ENABLED=false`) |
| Eval Harness (`POST /api/eval/actors`) & Python Simulator | **DONE** | `EVAL_ENABLED=true` on Railway; `300/300` local sim in `53.88 s` post-bonus (`80.56 s` Phase 11) |
| React 19 Frontend (4 Role Dashboards + Maps + Demo Mode) | **DONE** | Deployed on Vercel (`https://tomato-live-smoky-two.vercel.app`) |
| Explicit CORS Allowlist (`CORS_ALLOWED_ORIGINS`) | **DONE** | Wildcard `*` rejected, evil origin `403`, Vercel origin verified; exposes `Retry-After` / `X-RateLimit-*` |
| Order Batching (max 2, pickup `1.5 km`, delivery `3.0 km`, batch ETA) | **DONE (Live Verified)** | `OrderBatchCompatibilityEvaluatorTest` + `OrderBatchingIT` (`188/188` green) + Railway deploy `d0435e8f` live batch/cap/ETA/delivery-release checks |
| Surge-Aware Assignment (opt-in, no price changes) | **DONE (Live Verified)** | `SurgeAssignmentStrategyTest` + `DispatchSurgeAssignmentIT` + Railway deploy `d0435e8f` (`DISPATCH_SURGE_ENABLED=true`, `6.0 km` expansion, total unchanged) |
| Distributed Redis Rate Limiting (Lua + TTL, fail-open) | **DONE (Live Verified)** | `RedisRateLimiterTest` + `ClientIpResolverTest` + `DistributedRateLimit*IT` + Railway live `429` (`Retry-After: 43`, `Limit: 30`, `Remaining: 0`) |
| Multi-instance SSE & Menu Catalogue Pricing | **DEFERRED** | Single-instance `InMemoryTrackingRouter`; client `unit_price` snapshot |

---

## Test Logins & Safe Demo Access

No default passwords, admin credentials, or real JWT tokens are hardcoded or committed anywhere in this repository.

1. **Instant safe exploration (zero login required):** Open **`https://tomato-live-smoky-two.vercel.app/login`** and click any **Demo Mode** card (`Customer Demo`, `Restaurant Demo`, `Rider Demo`, `Admin Demo`) to explore all four role dashboards with clearly labeled mock data and live simulated map movement.
2. **Live API self-service testing:** Use the **Create Account** tab (or `POST /api/auth/register`) to register fresh `CUSTOMER`, `RESTAURANT`, or `RIDER` accounts. Public registration intentionally forbids `ADMIN`.
3. **Automated evaluator bootstrap:** While `EVAL_ENABLED=true` on Railway, call `POST /api/eval/actors` to create isolated persisted riders, restaurants, and customers with valid JWTs and fresh Redis GEO coordinates.

---

## AI Usage Log

This repository was developed with AI coding-agent assistance (**Antigravity / Gemini**), guided by explicit phase specifications and independently verified via automated execution at each stage:

- **Backend architecture & implementation (Phases 1–8):** Generated and refined Spring Boot modular monolith code, Flyway migrations `V1`–`V5`, Redis Lua scripts, transactional outbox dispatch, SSE tracking, grounded AI support tools, evaluation actor hook, Python simulator, and `CorsProperties` / `SecurityConfig` CORS allowlist.
- **Verification & bug fixing (Phases 9–14):** AI executed and triaged real Maven unit + PostgreSQL 16/Redis 7 Testcontainers tests (`156/156` in Phase 12; `87/87` unit post-CORS), Docker Compose `prod` builds, local 200- and 300-order simulations, Railway HTTP/SSE audits (`46/46`), and Chrome QA across desktop/tablet/mobile.
- **Frontend & deployment (Phases 13–15+):** Generated the React 19/TypeScript/Tailwind/Leaflet frontend (`frontend/`), fixed issues surfaced by QA (infinite GPS-sim effect loop, ETA parity, Leaflet popup DOM escaping for XSS, stale rider availability UI sync, enum alignment), deployed the backend on Railway and frontend on Vercel, and captured light-theme headless Chrome screenshots.
- **Engineering boundaries:** No fabricated metrics, URLs, or CVE scan claims were accepted; unverified external items (e.g., commercial LLM keys, Trivy/OWASP CVE scan, 50k/day multi-replica production peak) are explicitly documented as limitations. All final architectural choices, account sign-ins, and secret management remained under the repository owner's control.

---

## Known Limitations & Deployment Status

- **Public Deployment (Vercel + Railway `trial` / `$0`, no paid plan):**
  - **Live Frontend (Vercel):** `https://tomato-live-smoky-two.vercel.app`
  - **Backend API (Railway):** `https://tomato-live-api-production-ca40bf90.up.railway.app`
  - **Swagger UI:** `https://tomato-live-api-production-ca40bf90.up.railway.app/docs`
  - **OpenAPI JSON:** `https://tomato-live-api-production-ca40bf90.up.railway.app/v3/api-docs` (`29` paths)
  - **Health:** `https://tomato-live-api-production-ca40bf90.up.railway.app/actuator/health` (`200 UP`)
  - **CORS:** Explicit allowlist via `CORS_ALLOWED_ORIGINS=https://tomato-live-smoky-two.vercel.app` (wildcard `*` rejected; `evil.example.com` returns `403`). Cross-origin JWT auth (`GET /api/auth/me` `200`, `POST /api/orders` `201`) and `fetch()` SSE streaming (`GET /api/orders/{id}/track` `200 text/event-stream`) verified directly in Chrome with `0` CORS errors.
  - **Architecture:** Vercel static SPA (`frontend/`, `vercel.json` SPA rewrites & security headers) → `3` Railway services (`tomato-live-api`, private `Postgres` `18.7` with `500 MB` persistent volume, private `Redis` `7.4.12` with `--requirepass` and no extra volume) in region `ams`, capped at `0.5 GB` RAM / `1 vCPU` per service (`JAVA_TOOL_OPTIONS="-Xmx256m -XX:MaxMetaspaceSize=128m -Xss256k -XX:+UseSerialGC -XX:ReservedCodeCacheSize=48m"`).
  - **Free/Trial Caveats:** Active `1s`/`2s`/`10s` schedulers prevent Railway's `5–10m` outbound-inactivity sleep while running; measured idle RAM (`~441 MiB` combined) + CPU + `0.5 GB` volume projects **`~$4.6–$4.9/mo`** (near the `$5.00` monthly credit ceiling; Railway hard-stops services when credits run out). Do not run the 300-order stress test against the Free/Trial deployment. `EVAL_ENABLED=true` is enabled for challenge evaluation — set it to `false` afterward. Flyway `11.7.2` logs a harmless version warning against PostgreSQL `18.7` (`V1`–`V5` applied cleanly in `0.269s`).
- **Single-Instance Scope:** `InMemoryTrackingRouter` (SSE) is scoped to one JVM instance (swap to Redis Pub/Sub before horizontal scaling). Rate limiting is now Redis-backed via Lua scripts (`RedisRateLimiter`), with `SupportRateLimiter` retained as a bounded in-memory fallback when Redis is transiently unreachable.
- **Bonus Features Deployment Status:** Distributed rate limiting, max-2 order batching with batch-aware ETA, and surge-aware assignment (`DISPATCH_SURGE_ENABLED=true` on Railway; `false` default in `application.yml`) are **deployed and verified live on Railway** (`d0435e8f-2054-408e-b383-f5f89223e241`, commit `f756af0`, `188/188` Maven tests). Unauthenticated IP rate limiting uses `RATE_LIMIT_TRUST_FORWARDED_HEADERS=false`, so Railway's rotating proxy pool distributes `/api/auth/register` hits across multiple `remoteAddr` keys until proxy hop count is verified.
- **External LLM & Catalogue Pricing:** `OpenAiCompatibleLlmClient` was tested via embedded HTTP mock server / deterministic fallback (no commercial LLM credentials configured). Order `unit_price` values are provisional client-supplied snapshots pending menu catalogue lookup.
- **Hardening Deferred:** Single active `PAYMENT_WEBHOOK_SECRET`, optional gateway/WAF rate limiting ahead of Tomcat, proxy header verification before enabling `RATE_LIMIT_TRUST_FORWARDED_HEADERS=true` on Railway, and CI CVE scanning (Trivy / OWASP Dependency-Check not installed locally).
- **Repo Visibility:** Public on GitHub (`https://github.com/swarajborse/Tommato`).
