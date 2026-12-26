# Tomato Live — Backend

Tomato Live is a high-reliability food delivery backend built to scale to **50,000 daily orders** in a single city.

- **Phase 1** established the modular monolith, PostgreSQL + Flyway schema governance, stateless JWT authentication, BCrypt password hashing, RBAC, request validation, uniform API envelopes, and OpenAPI/Swagger (`/docs`).
- **Phase 2** added **Order Management, State Machine & Idempotency**: idempotent order placement (`POST /api/orders`), server-authoritative `BigDecimal` pricing, item snapshots, locked order lifecycle transitions (`POST /api/orders/{id}/status`), chronological status history, and a payment eligibility boundary.
- **Phase 3** added **Payment Webhook, HMAC Verification & Replay Protection**: PostgreSQL-backed `V3__payment_management.sql` (`payments`, `payment_webhook_events`, `payment_webhook_attempts`), mock payment initiation (`POST /api/payments/initiate`), raw-body HMAC-SHA256 webhook verification (`POST /api/payments/webhook`), timestamp replay protection, durable event idempotency, and live PostgreSQL `OrderPaymentEligibilityChecker` integration.
- **Phase 4** added **Rider Management, Redis GEO, Location Ingestion & Offline Detection**: additive `V4__rider_management_extensions.sql`, `POST /api/riders/{id}/location`, `PATCH /api/riders/me/availability`, atomic Redis 7 Lua scripts across `tomato:riders:geo`, `tomato:riders:last_seen`, and `tomato:riders:availability`, background 60s offline detection, `RiderLocationQueryService` (`GEOSEARCH`), and `RiderDispatchEligibilityService`.
- **Phase 5** added **Asynchronous Dispatch Engine, Rider Offers & Concurrency Safety**: transactional outbox (`V5__dispatch_engine.sql`), `@TransactionalEventListener(AFTER_COMMIT)` `@Async` dispatch worker + `FOR UPDATE SKIP LOCKED` recovery poller, Redis GEO nearest-rider candidate discovery, 30s configurable rider offers (`GET /api/riders/{id}/offers`, `POST /api/riders/{id}/offers/{offerId}/accept`, `POST /api/riders/{id}/offers/{offerId}/reject`), strict PostgreSQL lock ordering (`orders -> dispatch_workflows -> dispatch_offers -> riders`) with partial unique indexes, offer expiration cascade, assigned-rider `PICKED_UP -> DELIVERED` capacity release, and Micrometer `tomato.dispatch.*` observability metrics.
- **Phase 6** added **Real-Time Order Tracking, SSE & ETA Calculation**: `GET /api/orders/{id}/track` (`text/event-stream`), committed initial snapshot recovery with `Last-Event-ID` monotonic sequence ordering, after-commit domain event streaming (`order_status`, `rider_assigned`, `rider_location`, `eta_update`, `order_delivered`, `order_cancelled`, `heartbeat`), isolated per-order routing for multi-order riders, Haversine `EtaCalculationService` with stage-aware pre/post-pickup estimates, bounded SSE connection management, and Micrometer `tomato.tracking.*` metrics.
- **Phase 7** added **AI Support Agent, Backend Tool Calling & Delay Classification**: `POST /api/support/ask` (read-only grounded assistant orchestrated over 5 service-backed backend tools: `OrderLookup`, `OrderTimeline`, `RiderLocation`, `EtaTool`, `DispatchHistory`), `GET /api/admin/orders/{id}/delay-analysis` (deterministic evidence-based classification across 7 delay classes + confidence rules), environment-driven OpenAI-compatible HTTP client with strict grounding guard & deterministic fallback (`DETERMINISTIC_FALLBACK`), prompt-injection sanitization, per-user rate limiting (`429`), and Micrometer `tomato.support.*` metrics.
- **Phase 8** adds **Evaluation Actor Bootstrap & Load Simulator**: feature-flagged `POST /api/eval/actors` (`EVAL_ENABLED=false` default returning `404` before validation; repeatable persisted actors, real HS256 JWTs, and Redis GEO + heartbeat seeding when enabled), Python 3 stdlib HTTP load simulator (`tools/simulator/simulate.py`), cross-platform raw-body webhook signer (`tools/simulator/sign_webhook.py`), `docs/SECURITY_AUDIT.md`, `docs/SIMULATOR.md`, and end-to-end / extended concurrency ITs.
- **Phase 9** adds **Independent Evaluator Audit & Hardening**: bounds SSE `orderSequences` / status dedup caches (`InMemoryTrackingRouter`, `InMemoryTrackingEventPublisher`), prevents coarse rate-limit wipes (`SupportRateLimiter`), removes repository coupling from `AdminDispatchController`, and documents clean-start evaluator contracts.

> **Important Evaluator Contract Notes**
> 1. **Uniform Response Envelope:** Every REST endpoint returns `{ "success": true, "data": { ... }, "timestamp": "..." }` (e.g. `data.id`, `data.status`, `data.total`, `data.offers[]`, `data.{riders,restaurants,customers}`).
> 2. **Payment Webhook Precondition:** Per Phase 3 security rules ("missing payment records must never be considered successful"), call `POST /api/payments/initiate` **before** sending a signed `payment.succeeded` event to `POST /api/payments/webhook`; otherwise the webhook returns HTTP `404`.
> 3. **Evaluation Actor Endpoint:** `POST /api/eval/actors` is disabled by default (`404`). Set `EVAL_ENABLED=true` explicitly when running automated evaluation or the load simulator.
> 4. **Production Docker Compose Secrets:** `docker-compose.yml` defaults to `SPRING_PROFILES_ACTIVE=prod`, which **requires** `POSTGRES_PASSWORD`, `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET`, `ADMIN_EMAIL`, and `ADMIN_PASSWORD` (startup fails fast if any is blank or placeholder).

---

## Technology Stack

- **Language & Runtime:** Java 21
- **Framework:** Spring Boot 3.5.7 (Web, Security, Data JPA, Data Redis, Scheduling, Validation, Actuator)
- **Database & Migrations:** PostgreSQL 16 + Flyway (`11.7.2`) + HikariCP
- **Spatial & Heartbeat Store:** Redis 7 + Lettuce (`GEOADD`, `GEOSEARCH`, `ZSET`, `HASH`, Lua)
- **Security & Auth:** Spring Security + JJWT (`0.12.7`, HMAC-SHA256) + BCrypt
- **API Documentation:** Springdoc OpenAPI (`2.8.13`, Swagger UI at `/docs`)
- **Build & Testing:** Maven / Maven Wrapper, JUnit 5, Mockito, Testcontainers (PostgreSQL 16 + Redis 7)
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
├── rider/        # Rider entity, RiderAvailabilityStatus, RiderLocationService, RedisRiderLocationStore,
│                 # RiderLocationQueryService, RiderDispatchEligibilityService, RiderOfflineDetectionService,
│                 # RiderOfflineMonitor, RiderController, RiderLocationController, DTOs
├── admin/        # AdminBootstrapRunner, AdminBootstrapService, AdminService, AdminController, AdminRiderController, DTOs
├── order/        # Order, OrderItem, OrderStatusHistory, OrderIdempotency, OrderStateMachine, OrderPricingService,
│                 # OrderRequestHashService, OrderCreationTxService, OrderService, OrderStatusService,
│                 # OrderPaymentEligibilityChecker, OrderDispatchHook, OrderController
├── dispatch/     # DispatchWorkflow, DispatchOffer, DispatchOutboxEvent, DispatchHistory, DispatchWorkflowService,
│                 # DispatchWorkerService, DispatchExpirationService, RiderOfferService, DefaultOrderDispatchHook,
│                 # DispatchOutboxListener, DispatchWorkerScheduler, DispatchExpirationScheduler,
│                 # RiderOfferController, AdminDispatchController, DispatchMetrics
├── tracking/     # OrderTrackingController, OrderTrackingService, OrderTrackingAuthorizationService,
│                 # TrackingRouter, InMemoryTrackingRouter, TrackingEventPublisher, InMemoryTrackingEventPublisher,
│                 # EtaCalculationService, TrackingDomainEventListener, SseHeartbeatScheduler, TrackingMetrics, DTOs
├── support/      # SupportController, AdminDelayAnalysisController, SupportService, SupportAgent,
│                 # SupportIntentClassifier, OrderLookupTool, OrderTimelineTool, RiderLocationTool, EtaTool,
│                 # DispatchHistoryTool, DelayAnalysisService, OpenAiCompatibleLlmClient,
│                 # DeterministicSupportResponseGenerator, SupportPromptSanitizer, SupportGroundingGuard, SupportRateLimiter
├── eval/         # EvalController (POST /api/eval/actors), EvalActorService, EvalProperties, DTOs (feature-flagged)
└── payment/      # Payment, PaymentWebhookEvent, PaymentWebhookAttempt, MockPaymentProvider, PaymentService,
                  # WebhookSignatureService, PaymentWebhookService, WebhookProcessingTxService,
                  # DatabaseOrderPaymentEligibilityChecker, PaymentController, PaymentWebhookController
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) (and [ARCHITECTURE.md](ARCHITECTURE.md)) for component, ER, Redis GEO, offline monitor, idempotency, and state machine diagrams.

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
| `PAYMENT_WEBHOOK_SECRET` | HMAC-SHA256 webhook signing secret | Required at startup (must not be placeholder in `prod`) |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | Webhook timestamp tolerance window | Positive integer seconds, default `300` (5 minutes) |
| `REDIS_HOST` | Redis 7 host | Default `localhost` (`redis` in Docker Compose); required in `prod` |
| `REDIS_PORT` | Redis 7 port | Default `6379` |
| `REDIS_PASSWORD` | Redis password | Optional locally; empty if unauthenticated |
| `RIDER_OFFLINE_THRESHOLD_SECONDS` | Seconds without ping before rider becomes `OFFLINE` | Default `60` |
| `RIDER_MAX_AGE_SECONDS` | Maximum heartbeat age considered online/fresh | Default `60` |
| `RIDER_SEARCH_RADIUS_KM` | Default `GEOSEARCH` dispatch candidate radius | Default `5` km |
| `RIDER_OFFLINE_CHECK_INTERVAL_MS` | Background offline monitor sweep interval | Default `10000` ms |
| `DISPATCH_SEARCH_RADIUS_KM` | Async dispatch candidate search radius | Default `5` km |
| `DISPATCH_OFFER_TIMEOUT_SECONDS` | Per-rider offer acceptance window before expiration | Default `30` seconds |
| `DISPATCH_MAX_ATTEMPTS` | Max offer attempts per order before `EXHAUSTED` retry cooldown | Default `10` |
| `DISPATCH_OUTBOX_POLL_INTERVAL_MS` | Recovery poller interval (`FOR UPDATE SKIP LOCKED`) | Default `1000` ms |
| `DISPATCH_EXPIRATION_CHECK_INTERVAL_MS` | Expired pending offer sweep interval | Default `2000` ms |
| `DISPATCH_EXHAUSTED_RETRY_DELAY_SECONDS` | Cooldown before retrying an `EXHAUSTED` workflow | Default `30` seconds |
| `DISPATCH_WORKER_ENABLED` | Enable async dispatch & expiration background workers | Default `true` |
| `TRACKING_SSE_TIMEOUT_MS` | Maximum idle/stream SSE connection timeout | Default `1800000` (30 min) |
| `TRACKING_SSE_HEARTBEAT_INTERVAL_MS` | Interval for SSE `heartbeat` frames | Default `15000` ms |
| `TRACKING_SSE_MAX_CONNECTIONS_PER_ORDER` | Maximum concurrent SSE streams per order | Default `20` |
| `TRACKING_SSE_MAX_TOTAL_CONNECTIONS` | Maximum concurrent SSE streams per instance | Default `5000` |
| `TRACKING_ETA_AVERAGE_SPEED_KMH` | Nominal rider speed used in Haversine ETA calculation | Default `25` km/h |
| `TRACKING_ETA_PICKUP_BUFFER_MINUTES` | Pre-pickup restaurant handoff buffer added before `PICKED_UP` | Default `3` min |
| `TRACKING_ETA_MINIMUM_SPEED_KMH` | Floor speed preventing unrealistic ETA inflation | Default `5` km/h |
| `AI_ENABLED` | Enable external OpenAI-compatible HTTP LLM calls | Default `false` (deterministic fallback active) |
| `AI_PROVIDER` | Informational provider label (e.g. `openai-compatible`) | Optional |
| `AI_BASE_URL` | Base URL for Chat Completions endpoint | Default `https://api.openai.com/v1` |
| `AI_API_KEY` | Provider API key (never committed; env only) | Required only when `AI_ENABLED=true` |
| `AI_MODEL` | Target LLM model identifier | Required only when `AI_ENABLED=true` |
| `AI_TIMEOUT_MS` | LLM HTTP connect/request timeout | Default `10000` ms |
| `AI_MAX_OUTPUT_TOKENS` | Max tokens requested from LLM | Default `250` |
| `AI_MAX_QUESTION_LENGTH` | Max allowed customer question length | Default `500` chars |
| `AI_RATE_LIMIT_PER_MINUTE` | Per-user support endpoint limit | Default `30` req/min |
| `DELAY_RESTAURANT_PREP_MINUTES` | Threshold for `RESTAURANT_PREPARATION_DELAY` | Default `20` min |
| `DELAY_DISPATCH_WAIT_MINUTES` | Threshold for `DISPATCH_DELAY` | Default `5` min |
| `DELAY_TRAVEL_BUFFER_MINUTES` | Buffer over Haversine route time for `DELIVERY_TRAVEL_DELAY` | Default `10` min |
| `DELAY_RIDER_STALE_SECONDS` | Heartbeat staleness threshold for delay analysis | Default `60` s |
| `EVAL_ENABLED` | Enable `POST /api/eval/actors` evaluation bootstrap endpoint | Default `false` (`404` when disabled) |
| `EVAL_MAX_RIDERS` | Max riders per `POST /api/eval/actors` call | Default `500` |
| `EVAL_MAX_RESTAURANTS` | Max restaurants per `POST /api/eval/actors` call | Default `100` |
| `EVAL_MAX_CUSTOMERS` | Max customers per `POST /api/eval/actors` call | Default `1000` |

---

## Running Locally

### 1. Start PostgreSQL and Redis 7 with Docker Compose

```bash
docker compose up -d postgres redis
```

*(If host port `5432` or `6379` is already in use locally, set `POSTGRES_PORT` or `REDIS_PORT` in `.env` and update `DATABASE_URL` / `REDIS_PORT` accordingly.)*

### 2. Start the Spring Boot Application

On Linux/macOS:
```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

On Windows PowerShell:
```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

Flyway automatically runs `V1__initial_schema.sql`, `V2__order_management.sql`, `V3__payment_management.sql`, `V4__rider_management_extensions.sql`, and `V5__dispatch_engine.sql` on startup, and Hibernate verifies the schema (`ddl-auto: validate`).

### 3. Run the Full Stack via Docker Compose

Ensure `.env` (or shell environment) defines `POSTGRES_PASSWORD`, `JWT_SECRET` (>= 32 bytes), `PAYMENT_WEBHOOK_SECRET`, `ADMIN_EMAIL`, and `ADMIN_PASSWORD` (and `EVAL_ENABLED=true` if running evaluation/simulator):

```bash
docker compose up --build -d
```

For clean evaluation runs with the `local` profile (less strict admin defaults), set `SPRING_PROFILES_ACTIVE=local` in `.env`.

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
- **Payment Eligibility:** `PLACED -> ACCEPTED` is blocked (`409 PAYMENT_REQUIRED`) unless `DatabaseOrderPaymentEligibilityChecker` finds a `SUCCEEDED` payment record settled via verified webhook.
- **Ownership Policy:** Non-owning customers/restaurants receive a consistent non-disclosing `404 Not Found`; unassigned `RIDER` access returns `403 Forbidden`; the assigned `RIDER` can view their assigned order and transition `READY -> PICKED_UP -> DELIVERED`.

### Payment Integration & Signed Webhook Verification (Phase 3)

#### Initiate Pending Payment (Helper endpoint — CUSTOMER only)
```bash
curl -X POST http://localhost:8080/api/payments/initiate \
  -H "Authorization: Bearer <CUSTOMER_JWT>" \
  -H "Content-Type: application/json" \
  -d '{
    "order_id": "<ORDER_UUID>"
  }'
```

- Uses server-side `orders.total` and `orders.currency` (`PENDING` status). Client-submitted amounts are ignored.
- Returns `201 Created` on initial creation or `200 OK` returning an existing `PENDING` payment.

#### Process Payment Provider Webhook (`POST /api/payments/webhook`)

Expected `X-Signature` header format computed over `<t>.<exact_raw_request_body>`:

```text
X-Signature: t=<unix_seconds>,v1=<hex_hmac_sha256>
```

You can generate and optionally submit a raw-body signature locally using the helper script (without re-serializing JSON):

```bash
cat > /tmp/webhook.json <<'EOF'
{"id":"evt_local_1","type":"payment.succeeded","data":{"order_id":"<ORDER_UUID>","amount":600.00}}
EOF

PAYMENT_WEBHOOK_SECRET="<YOUR_WEBHOOK_SECRET>" ./scripts/sign-webhook.sh /tmp/webhook.json http://localhost:8080/api/payments/webhook
```

- **Signature & Replay Rules:** Constant-time comparison (`MessageDigest.isEqual`) against exact received bytes; timestamps outside `±PAYMENT_WEBHOOK_TOLERANCE_SECONDS` are rejected with `401 INVALID_WEBHOOK_SIGNATURE`.
- **Idempotency & Conflicts:** Same `(id, raw SHA-256 hash)` within tolerance returns `200 OK` (`duplicate: true`); same `id` with a different payload returns `409 WEBHOOK_PAYLOAD_CONFLICT`.
- **Strict Separation:** A verified `payment.succeeded` webhook updates `payments` to `SUCCEEDED` (`paid_at` recorded) and unlocks restaurant acceptance — it never automatically sets the order to `ACCEPTED` or assigns a rider.

### Rider Location, Redis GEO & Offline Detection (Phase 4)

#### Ingest Rider Location Heartbeat (`RIDER` own ID or `ADMIN`)
```bash
curl -X POST http://localhost:8080/api/riders/<RIDER_UUID>/location \
  -H "Authorization: Bearer <RIDER_JWT>" \
  -H "Content-Type: application/json" \
  -d '{
    "lat": 19.8762,
    "lng": 75.3433,
    "accuracy": 8.5,
    "timestamp": "2026-12-24T12:00:00Z"
  }'
```

- Server receive time is authoritative for heartbeat freshness (`last_seen`). Client `timestamp` is never trusted for online status.
- Atomically updates `tomato:riders:geo` (`GEOADD`), `tomato:riders:last_seen` (`ZADD`), and `tomato:riders:availability` (`HSET`) via Lua without persisting 5-second pings to PostgreSQL.
- Returns `503 SERVICE_UNAVAILABLE` if Redis is unavailable (no silent fallback to stale PostgreSQL coordinates).

#### Toggle Operational Availability (`RIDER` only)
```bash
curl -X PATCH http://localhost:8080/api/riders/me/availability \
  -H "Authorization: Bearer <RIDER_JWT>" \
  -H "Content-Type: application/json" \
  -d '{
    "status": "BUSY"
  }'
```

- Setting `AVAILABLE` without a fresh Redis heartbeat keeps effective `availabilityStatus` as `OFFLINE` until a valid location ping arrives.
- Operationally unavailable or full-capacity riders keep updating coordinates without flipping to `AVAILABLE`.

#### Search Nearby Available Riders (`ADMIN` inspection endpoint)
```bash
curl "http://localhost:8080/api/admin/riders/nearby?lat=19.8762&lng=75.3433&radiusKm=5&limit=20" \
  -H "Authorization: Bearer <ADMIN_JWT>"
```

- Executes Redis 7 `GEOSEARCH`, verifies heartbeat freshness (`tomato.rider.location.max-age-seconds`), filters non-`AVAILABLE` riders, and confirms durable PostgreSQL `active`, `operationally_available`, and `assigned_order_count < capacity`.

### Asynchronous Dispatch & Rider Offers (Phase 5)

When an order becomes `READY`, dispatch runs asynchronously via transactional outbox + Redis GEO candidate lookup without blocking the HTTP request thread.

#### View Pending Rider Offers (`RIDER` own ID only)
```bash
curl http://localhost:8080/api/riders/<RIDER_UUID>/offers \
  -H "Authorization: Bearer <RIDER_JWT>"
```

- Returns active `PENDING` offers before `expires_at` (`offers[].offer_id`, `offers[].order_id`, restaurant location/delivery coordinates) without exposing unnecessary customer PII.

#### Accept a Pending Offer (`RIDER` own offer only)
```bash
curl -X POST http://localhost:8080/api/riders/<RIDER_UUID>/offers/<OFFER_UUID>/accept \
  -H "Authorization: Bearer <RIDER_JWT>"
```

- Validates live online heartbeat in Redis, then atomically locks `orders -> dispatch_workflows -> dispatch_offers -> riders` in PostgreSQL, checking `now < expires_at`, `READY` + unassigned order, `PAID` payment, and `assigned_order_count < capacity`. Returns `409 Conflict` (`OFFER_EXPIRED` / `DISPATCH_CONFLICT`) on late/conflicting attempts.

#### Reject a Pending Offer (additional endpoint, `RIDER` own offer only)
```bash
curl -X POST http://localhost:8080/api/riders/<RIDER_UUID>/offers/<OFFER_UUID>/reject \
  -H "Authorization: Bearer <RIDER_JWT>"
```

- Atomically marks the offer `REJECTED`, excludes the rider for this order, and enqueues an outbox event for the next nearest eligible rider.

#### Assigned Rider Pickup, Delivery & Admin Dispatch Inspection
```bash
# Transition READY -> PICKED_UP (assigned RIDER)
curl -X POST http://localhost:8080/api/orders/<ORDER_UUID>/status \
  -H "Authorization: Bearer <RIDER_JWT>" \
  -H "Content-Type: application/json" \
  -d '{"status": "PICKED_UP", "reason": "Picked up at restaurant"}'

# Transition PICKED_UP -> DELIVERED (releases rider capacity slot once)
curl -X POST http://localhost:8080/api/orders/<ORDER_UUID>/status \
  -H "Authorization: Bearer <RIDER_JWT>" \
  -H "Content-Type: application/json" \
  -d '{"status": "DELIVERED", "reason": "Delivered to customer"}'

# Inspect dispatch workflow & offer audit trail (ADMIN only)
curl http://localhost:8080/api/admin/dispatch/orders/<ORDER_UUID> \
  -H "Authorization: Bearer <ADMIN_JWT>"
```

### Real-Time Order Tracking, SSE & ETA Calculation (Phase 6)

#### Subscribe to Order SSE Stream (`GET /api/orders/{id}/track`)
```bash
curl -N http://localhost:8080/api/orders/<ORDER_UUID>/track \
  -H "Authorization: Bearer <CUSTOMER_JWT>" \
  -H "Accept: text/event-stream"
```

- **Authorization:** Owning `CUSTOMER`, owning `RESTAURANT`, and `ADMIN` may subscribe. `RIDER` callers receive `403 Forbidden`; non-owning customers/restaurants receive non-disclosing `404 Not Found`; unauthenticated calls receive `401 Unauthorized` before opening a stream.
- **Event Types:**
  - `snapshot`: initial committed state (`order_id`, `order_status`, `rider` coordinates if fresh in Redis GEO, Haversine `eta` estimate, `recovery_mode: "LATEST_SNAPSHOT"`).
  - `order_status`: emitted after PostgreSQL commit on transitions (`PLACED`, `ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`).
  - `rider_assigned`: emitted after atomic offer acceptance (`rider_id`, `assigned_at`, initial `eta`).
  - `rider_location`: emitted on each live rider GPS ping for that rider's active assigned `READY`/`PICKED_UP` orders only (cross-customer isolation enforced).
  - `eta_update`: Haversine distance + configurable speed estimate (`rider -> restaurant -> delivery + pickup_buffer` before `PICKED_UP`; `rider -> delivery` after `PICKED_UP`). Unavailable before assignment or when rider GPS is stale/offline.
  - `order_delivered` / `order_cancelled`: terminal notification followed by clean SSE completion.
  - `heartbeat`: periodic keep-alive (`TRACKING_SSE_HEARTBEAT_INTERVAL_MS=15000`) detecting dead sockets.
- **Reconnection & Limitations:** Clients may pass `Last-Event-ID: <orderId>:<seq>` on reconnect; recovery delivers the **latest committed snapshot** (not full historical event replay) with a strictly higher monotonic `sequence` so stale client state cannot regress. Routing currently uses `InMemoryTrackingRouter` behind `TrackingRouter` (single-instance scope; multi-instance fan-out requires replacing the router with Redis Pub/Sub).

#### Secure Browser Client Example (`fetch` Streaming)
Standard browser `EventSource` does not support custom `Authorization` headers. Rather than exposing long-lived JWTs in URL query strings, use a `fetch` stream reader:

```javascript
async function streamOrderTracking(orderId, jwtToken, onEvent) {
  let lastEventId = null;
  const headers = {
    Authorization: `Bearer ${jwtToken}`,
    Accept: "text/event-stream",
  };
  if (lastEventId) headers["Last-Event-ID"] = lastEventId;

  const response = await fetch(`/api/orders/${orderId}/track`, { headers });
  if (!response.ok) throw new Error(`Tracking denied (${response.status})`);

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    // Split on \n\n to parse id:, event:, and JSON data: frames cleanly
  }
}
```

### AI Support Agent & Delay Classification (Phase 7)

#### Ask Grounded Support Question (`POST /api/support/ask`)
```bash
curl -X POST http://localhost:8080/api/support/ask \
  -H "Authorization: Bearer <CUSTOMER_JWT>" \
  -H "Content-Type: application/json" \
  -d '{
    "order_id": "<ORDER_UUID>",
    "question": "Where is my order?"
  }'
```

- **Supported Intents & Selective Tools:** `ORDER_STATUS` (`order_lookup`, plus `dispatch_history` when asking about rider assignment), `ORDER_LOCATION` (`order_lookup`, `rider_location`, `eta_calculation`), `ETA_QUERY` (`order_lookup`, `rider_location` if assigned, `eta_calculation`), `DELAY_REASON` (all 5 tools + `delay_analysis`), `UNKNOWN` (`order_lookup` only).
- **Grounding & Fallback:** Uses `OpenAiCompatibleLlmClient` only when `AI_ENABLED=true`, `AI_API_KEY`, and `AI_MODEL` are configured and no prompt injection is suspected. `SupportGroundingGuard` rejects hallucinated statuses, fabricated ETAs, fake rider assignments, or leaked secrets, falling back transparently to `DeterministicSupportResponseGenerator` (`response_source: "DETERMINISTIC_FALLBACK"`).
- **Security:** Read-only; enforces ownership before tool execution (`401`/`403`/`404`); ignores order IDs inside question text; sanitizes control chars & adversarial prompts; rate-limits at `30/min` (`429`).

#### Admin Operations Delay Analysis (`GET /api/admin/orders/{id}/delay-analysis`)
```bash
curl http://localhost:8080/api/admin/orders/<ORDER_UUID>/delay-analysis \
  -H "Authorization: Bearer <ADMIN_JWT>"
```

- **ADMIN only.** Deterministically evaluates `RESTAURANT_PREPARATION_DELAY`, `DISPATCH_DELAY`, `RIDER_UNAVAILABLE`, `RIDER_ACCEPTANCE_DELAY`, `RIDER_LOCATION_STALE`, `DELIVERY_TRAVEL_DELAY`, or `UNKNOWN`, returning `confidence` (`HIGH`, `MEDIUM`, `LOW`, `UNKNOWN`), supporting `evidence`, and explicit `limitations`.

### Evaluation Actors & HTTP Load Simulator (Phase 8)

#### Bootstrap Evaluation Actors (`POST /api/eval/actors`, requires `EVAL_ENABLED=true`)
```bash
curl -X POST http://localhost:8080/api/eval/actors \
  -H "Content-Type: application/json" \
  -d '{
    "riders": 100,
    "restaurants": 10,
    "customers": 200,
    "near": { "lat": 19.8762, "lng": 75.3433 },
    "rider_capacity": 2,
    "namespace": "eval"
  }'
```

- Returns HTTP `404` when `EVAL_ENABLED=false` (default), even for empty or invalid payloads.
- Repeatably persists/reuses isolated `@eval.tomatolive.internal` users and role profiles, seeds rider coordinates and fresh heartbeats in Redis GEO, and returns real HS256 JWTs (`data.riders`, `data.restaurants`, `data.customers`) with zero password fields exposed.

#### Run Standalone Load Simulator (`tools/simulator/simulate.py`)
```bash
PAYMENT_WEBHOOK_SECRET="<YOUR_WEBHOOK_SECRET>" \
python3 tools/simulator/simulate.py \
  --base-url http://localhost:8080 \
  --riders 100 --restaurants 10 --customers 200 --orders 200 \
  --rider-capacity 2 --location-interval 5 --concurrency 16 --seed 42
```

- Python 3 standard library only (zero `pip install` needed). See [docs/SIMULATOR.md](docs/SIMULATOR.md) and [tools/simulator/sign_webhook.py](tools/simulator/sign_webhook.py) for Windows/PowerShell commands and report metrics.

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
- **Phase 3 (Complete):** Mock payment initiation, `V3__payment_management.sql` (`payments`, `payment_webhook_events`, `payment_webhook_attempts`), raw-body HMAC-SHA256 webhook verification (`POST /api/payments/webhook`), timestamp tolerance replay protection, durable event idempotency, PostgreSQL `OrderPaymentEligibilityChecker` integration, and webhook security/concurrency tests.
- **Phase 4 (Complete):** `V4__rider_management_extensions.sql`, `POST /api/riders/{id}/location`, `PATCH /api/riders/me/availability`, Redis 7 GEO/ZSET/HASH Lua integration, `RiderLocationQueryService` (`GEOSEARCH`), `RiderDispatchEligibilityService`, clock-driven 60s background offline monitor, `503` Redis outage handling, and PostgreSQL+Redis Testcontainers suites.
- **Phase 5 (Complete):** Asynchronous outbox dispatch engine (`V5__dispatch_engine.sql`), `@TransactionalEventListener(AFTER_COMMIT)` fast wakeup + `FOR UPDATE SKIP LOCKED` recovery poller, nearest-rider Redis GEO cascade, 30s offer timeout expiration, `GET /api/riders/{id}/offers`, `POST /api/riders/{id}/offers/{offerId}/accept`, `POST /api/riders/{id}/offers/{offerId}/reject`, atomic PostgreSQL locking & capacity enforcement, `READY -> PICKED_UP -> DELIVERED` rider transitions with idempotent capacity release, Micrometer metrics, and 7-scenario PostgreSQL Testcontainers concurrency verification.
- **Phase 6 (Complete):** Real-time `SseEmitter` order tracking (`GET /api/orders/{id}/track`), strict pre-stream authorization & cross-customer isolation, after-commit event propagation (`order_status`, `rider_assigned`, `rider_location`, `eta_update`, `order_delivered`, `order_cancelled`, `heartbeat`), explainable stage-aware Haversine `EtaCalculationService`, `Last-Event-ID` snapshot recovery, bounded SSE subscriber lifecycle + graceful `ContextClosedEvent` shutdown, and `OrderTrackingSseFoundationIT` / `OrderTrackingLifecycleAndReconnectIT` / `OrderTrackingEventIsolationIT` Testcontainers verification.
- **Phase 7 (Complete):** Read-only grounded AI support assistant (`POST /api/support/ask`) backed by 5 service-level tools, deterministic intent routing, prompt-injection sanitization & `SupportGroundingGuard`, environment-driven `OpenAiCompatibleLlmClient` with verified HTTP timeout/error fallback + `DeterministicSupportResponseGenerator`, deterministic `DelayAnalysisService` (`GET /api/admin/orders/{id}/delay-analysis`), per-user rate limiting, Micrometer `tomato.support.*` metrics, and PostgreSQL+Redis Testcontainers suites.
- **Phase 8 (Implemented — Docker verification pending):** Feature-flagged `POST /api/eval/actors`, standalone Python 3 HTTP load simulator (`tools/simulator/simulate.py`), raw-body webhook signer (`tools/simulator/sign_webhook.py`), `docs/SECURITY_AUDIT.md`, `docs/SIMULATOR.md`, and end-to-end / extended concurrency ITs (`EndToEndWorkflowsIT`, `ExtendedConcurrencyAuditIT`).
- **Phase 9 (Audit & hardening complete):** Independent evaluator audit ([docs/PHASE_9_EVALUATOR_AUDIT.md](docs/PHASE_9_EVALUATOR_AUDIT.md)), fix plan ([docs/PHASE_9_FIX_PLAN.md](docs/PHASE_9_FIX_PLAN.md)), SSE sequence/dedup bounding, selective rate-limit pruning, controller-layer cleanup, and evaluator quickstart documentation.
- **Phase 10 (Verified locally):** Full `.\mvnw.cmd -B clean verify` (**`83/83` unit + `73/73` Testcontainers ITs = `156/156` passed**), clean `docker compose build --no-cache` + `prod`-profile startup, live HTTP/SSE/AI verification, PostgreSQL `EXPLAIN ANALYZE`, and `100`-rider / `200`-order simulator (**`200/200` delivered, `7,435/0` HTTP requests, `0` duplicate assignments, `0` capacity violations** — [report](reports/sim_report_20261226_110841.md), [verification](docs/PHASE_10_VERIFICATION.md)). Cloud deployment remains `NOT DEPLOYED`.
- **Phase 11 (Exact evaluator load & contract audit complete):** Executed exact `100`-rider / `10`-restaurant / `300`-customer / `300`-order / `120s` simulation (**`300/300` delivered in `80.56 s`, `0` failed, `0` pending, `11,259/0` HTTP reqs, `0` PG invariant violations** — [report](reports/sim_report_20261226_112340.md)), plus [API contract audit](docs/API_CONTRACT_AUDIT.md), [webhook replay security report](docs/WEBHOOK_REPLAY_SECURITY.md), and [dispatch walkthrough notes](docs/DISPATCH_WALKTHROUGH.md).
- **Deferred / Future:** Multi-instance Redis Pub/Sub SSE broadcast fan-out, Redis-backed rate limiting, trusted restaurant menu catalogue pricing, dual-secret webhook rotation, CORS allowlist, automated CVE scanning in CI, and live cloud deployment.
