# Phase 8 Analysis — Final Evaluation, Simulator, Concurrency, Security & Deployment Audit

## 1. Baseline Inspection Summary

- **Repository:** `e:\TTomato` (`https://github.com/swarajborse/Tommato.git`, branch `main`, HEAD `bfc0000`)
- **Stack:** Java 21 (Eclipse Temurin `21.0.12.1`), Spring Boot `3.5.7`, Maven `3.9.16`, PostgreSQL 16 (Flyway `V1`–`V5`), Redis 7 (`StringRedisTemplate` + atomic Lua scripts), JJWT `0.12.7`, Springdoc OpenAPI `2.8.13`, Testcontainers, Micrometer Actuator.
- **Baseline unit tests (`.\mvnw.cmd -B test`):** **79 / 79 passed** (`0` failures, `0` errors, `0` skips, `18.575s`).
- **Docker daemon note:** Docker Desktop was stopped at start of Phase 8 and launched for integration tests, Testcontainers, Docker build, and live simulator verification.
- **Disk space:** `E:` `61.68 GB` free, `C:` `14.55 GB` free.

---

## 2. Challenge Requirement-by-Requirement Audit

Status legend:
- `IMPLEMENTED` — implemented and verified by existing Phase 1–7 automated tests/live runs.
- `PARTIALLY IMPLEMENTED` — core exists, gap or verification item remains for Phase 8.
- `MISSING` — not yet implemented.
- `NOT VERIFIED` — exists or configured, requires fresh Phase 8 verification.

| Requirement | Current Implementation | Status | Phase 8 Action |
|---|---|---|---|
| JWT & role-based access (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`) | `SecurityConfig`, `JwtService`, `JwtAuthenticationFilter`, `AuthService`, `AdminBootstrapService` | IMPLEMENTED | Re-verify with eval-generated JWTs and full IT suite |
| Order creation & server-side pricing | `OrderController`, `OrderService`, `OrderCreationTxService`, `OrderPricingService`, `V2` | IMPLEMENTED | Re-verify contract (`id`, `status`, `total`) and E2E workflows |
| Order state machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, cancel policy) | `OrderStateMachine`, `OrderStatusService`, `OrderStatusHistory` | IMPLEMENTED | Cover full lifecycle including rider `PICKED_UP -> DELIVERED` in E2E suite |
| Order idempotency (`Idempotency-Key`, SHA-256 request hash, unique DB constraint) | `OrderService`, `OrderRequestHashService`, `OrderIdempotency`, `V2` | IMPLEMENTED | Re-verify in concurrency audit |
| Payment webhook HMAC-SHA256 + replay protection + idempotency | `PaymentWebhookController`, `WebhookSignatureService`, `PaymentWebhookService`, `WebhookProcessingTxService`, `V3` | IMPLEMENTED | Verify valid/forged/expired/duplicate webhooks, add cross-platform Python signer helper |
| Rider location ingestion (Redis GEO, atomic Lua, 5s updates without PG write per ping) | `RiderLocationController`, `RiderLocationService`, `RedisRiderLocationStore`, `V4` | IMPLEMENTED | Stress test 100 riders x 5s updates in simulator |
| Automatic offline detection (60s threshold, controllable `Clock`) | `RiderOfflineDetectionService`, `RiderOfflineMonitor` | IMPLEMENTED | Re-verify in regression suite |
| Async dispatch engine (transactional outbox, `AFTER_COMMIT` + poller, Redis GEO outside TX) | `DispatchWorkflowService`, `DispatchOutboxListener`, `DispatchWorkerScheduler`, `DispatchWorkerService`, `V5` | IMPLEMENTED | Verify Workflow A/B/C E2E and concurrency invariants |
| Rider offers (`GET /api/riders/{id}/offers`, accept, reject, 30s timeout cascade) | `RiderOfferController`, `RiderOfferService`, `DispatchExpirationService` | IMPLEMENTED | Re-verify full accept/reject/timeout cascade in E2E + simulator |
| Concurrency safety (row locks, partial unique indexes, capacity check) | Global lock order `orders -> dispatch_workflows -> dispatch_offers -> riders`, partial unique indexes in `V5` | PARTIALLY IMPLEMENTED | Add explicit multi-candidate deadlock note & verify all 12 Phase 8 concurrency scenarios |
| Real-time order tracking (`GET /api/orders/{id}/track` SSE) | `OrderTrackingController`, `OrderTrackingService`, `InMemoryTrackingRouter`, `TrackingDomainEventListener` | IMPLEMENTED | Verify inside full E2E Workflow A + isolation Workflow E + simulator SSE spot-check |
| ETA calculation (Haversine, stage-aware, stale detection) | `EtaCalculationService` | IMPLEMENTED | Re-verify in E2E suite |
| AI support agent (`POST /api/support/ask`, 5 service-backed tools, fallback) | `SupportController`, `SupportService`, `SupportAgent`, `OpenAiCompatibleLlmClient`, `DeterministicSupportResponseGenerator` | IMPLEMENTED | Note live external LLM vendor requires credentials outside repo |
| Delay classification (`GET /api/admin/orders/{id}/delay-analysis`) | `DelayAnalysisService`, `AdminDelayAnalysisController` | IMPLEMENTED | Re-verify in regression suite |
| Evaluation actor endpoint (`POST /api/eval/actors`) | Not present anywhere in repo | **MISSING** | Implement `com.tomato.eval` gated by `EVAL_ENABLED` (default `false`) |
| Standalone HTTP load simulator (`tools/simulator/`) + `reports/` | Not present | **MISSING** | Build Python 3 stdlib simulator and run actual 100-rider / 200-order test |
| OpenAPI documentation (`/docs`, `/v3/api-docs`) | `OpenApiConfig`, `OpenApiAndSwaggerIT` | PARTIALLY IMPLEMENTED | Update to `v8 (Phase 8)` and assert `/api/eval/actors` |
| Deployment readiness & Docker Compose verification | `Dockerfile`, `docker-compose.yml`, `.env.example`, `application-prod.yml` | NOT VERIFIED | Add `EVAL_*` env vars, run `docker build` + Compose up + health + simulator; note no external cloud deployment performed unless configured |
| Security audit (`docs/SECURITY_AUDIT.md`) & dependency check | No formal Phase 8 report yet | **MISSING** | Complete full audit & Maven dependency check |
| Challenge matrix (`docs/CHALLENGE_REQUIREMENTS.md`) | Not present | **MISSING** | Create evidence-backed matrix after final test & simulator runs |

---

## 3. API Contract Gap Audit

All core endpoints exist under `ApiResponse<T>` (`{ "success": true, "data": ..., "timestamp": "..." }`), matching Phase 1's repository-wide envelope standard:

| Method | Endpoint | Status | Notes |
|---|---|---|---|
| `POST` | `/api/orders` | Matches | Returns `data.id`, `data.status`, `data.total` (`201`). Requires `Idempotency-Key`. |
| `POST` | `/api/orders/{id}/status` | Matches | Enforces role/ownership/payment/state-machine rules. |
| `POST` | `/api/riders/{id}/location` | Matches | `lat`, `lng`, optional `accuracy`, `timestamp`. `RIDER` own ID or `ADMIN`. |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Matches | Atomic locked assignment (`200` / `409`). |
| `GET` | `/api/orders/{id}` | Matches | Owning customer/restaurant, assigned rider, or admin. |
| `GET` | `/api/orders/{id}/track` | Matches | `text/event-stream`, pre-stream JSON errors (`401`/`403`/`404`). |
| `POST` | `/api/eval/actors` | **To Add** | Feature-flagged (`EVAL_ENABLED=false` -> `404`). Returns `data.{riders,restaurants,customers}`. |
| `GET` | `/api/riders/{id}/offers` | Matches | Returns `data.offers[]` containing `offer_id`, `order_id`, coordinates, expiration. |
| `POST` | `/api/payments/webhook` | Matches | Verifies raw body HMAC-SHA256 `X-Signature`. **Important contract note:** intentionally requires a `PENDING` payment created via `POST /api/payments/initiate` first (Phase 3 security rule rejecting missing payment records). |
| `POST` | `/api/support/ask` | Matches | Read-only grounded answers with `order_id`, `answer`, `order_status`, `eta_minutes`, `sources`. |
| `GET` | `/docs` | Matches | Redirects to `/swagger-ui/index.html`; JSON schema at `/v3/api-docs`. |

---

## 4. Security Risks Identified

1. **`POST /api/eval/actors` exposure:** When `EVAL_ENABLED=true`, callers without a JWT can mint persisted accounts and real JWTs. Mitigation: default `EVAL_ENABLED=false` (returning `404` even on invalid request bodies), enforce strict `max-riders`/`max-restaurants`/`max-customers` caps, isolate emails to `@eval.tomatolive.internal`, log a prominent `WARN` at startup when enabled, and never expose passwords.
2. **Missing CORS configuration:** `SecurityConfig` omits `.cors(...)` — safe same-origin default (no wildcard `*` credential leak), but browser frontends on separate origins require an explicit allowlist.
3. **Auth / Order / Eval endpoint rate limiting:** Only `/api/support/ask` has `SupportRateLimiter` (`30 req/min/user`, in-memory). Production deployments should apply WAF/gateway rate limiting on `/api/auth/login`, `/api/auth/register`, `/api/orders`, and `/api/payments/webhook`.
4. **Provisional client-supplied order pricing:** By Phase 2 scope, `unit_price` comes from client payload until a trusted restaurant menu catalogue exists.
5. **Single webhook secret:** `WebhookSignatureService` supports one active `PAYMENT_WEBHOOK_SECRET` (no dual-secret rotation window yet).
6. **In-memory single-instance SSE & rate limiter:** `InMemoryTrackingRouter` and `SupportRateLimiter` are scoped to one JVM instance.
7. **Deployment webhook secret hygiene:** Required evaluator secret (`PAYMENT_WEBHOOK_SECRET`) must only be injected via deployment environment variables / `.env`, never committed to Git.

---

## 5. Concurrency & Performance Risks Identified

1. **Multi-candidate rider lock ordering in `DispatchWorkerService.commitOfferOrExhaust`:** When the nearest candidate rider is locked and found ineligible, the transaction keeps that lock while locking the next candidate in distance order (not sorted UUID order). Under rare high-contention fallback across two workers, PostgreSQL deadlock detection could abort one transaction, which `DispatchWorkerService` catches and retries via outbox. Sorting fallback retries or re-verifying cleanly mitigates risk. *(Documented; minimal risk while `findNearbyAvailableRiders` pre-filters eligible riders.)*
2. **Single-threaded scheduled fallback pollers:** `DispatchWorkerScheduler` (`BATCH_LIMIT = 20`, `1000ms`), `DispatchExpirationScheduler` (`2000ms`), and `RiderOfflineMonitor` (`10000ms`) share Spring's default scheduler unless sized for multi-job isolation. Fast-path `@Async("dispatchTaskExecutor")` (`core=8`, `max=24`, `queue=500`) absorbs immediate `READY` bursts.
3. **HikariCP pool size (`20`) vs burst load:** At 50,000 orders/day (~0.58 orders/sec average), pool `20` is ample, and steady-state 5s Redis location pings only open a brief read-only TX without writing PG rows. Peak bursts (e.g., 200 concurrent orders + 100 rider location updates + offer polls) may queue connections briefly under `connection-timeout: 10000`.
4. **Redis GEO scalability:** 100 riders x 12 pings/min = 20 pings/sec (`1,728,000/day`). Atomic Lua `GEOADD`/`ZADD`/`HSET` in Redis 7 handles this in sub-millisecond latency without PostgreSQL write pressure.
5. **Eval actor creation latency:** Hashing 310 individual BCrypt passwords sequentially would take ~20+ seconds. Using a fresh CSPRNG secret hashed once per eval request via `BCryptPasswordEncoder` (and discarding plaintext immediately) keeps actor creation fast while storing real BCrypt hashes and keeping passwords unusable/unexposed.

---

## 6. Deployment Risks

- `docker-compose.yml` defaults `SPRING_PROFILES_ACTIVE=prod` and requires `POSTGRES_PASSWORD`, `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET`, and (for `prod` startup validation) `ADMIN_EMAIL` and `ADMIN_PASSWORD`! Wait: check `StartupSecretsValidator.java` lines 90–92 — `ADMIN_EMAIL` and `ADMIN_PASSWORD` are mandatory in `prod`, while `docker-compose.yml` currently defaults them to `:-` (empty string) instead of failing fast in Compose interpolation. We will document this clearly and verify full `docker compose` startup with explicit env vars.
- Host Windows has a local PostgreSQL service on `5432`, so local Compose verification uses `POSTGRES_PORT=55432` and `REDIS_PORT=56379`.
- Cloud deployment credentials/target are not configured in this workspace; Phase 8 will prepare and verify a provider-neutral Docker Compose deployment locally without claiming an external cloud deployment occurred.

---

## 7. Final Testing Plan

1. **Eval Actor Module & Unit/IT Tests:** Disabled `404` (including invalid body), validation bounds, repeatable idempotency without duplicates, persisted DB entities, real JWT authentication against protected endpoints, Redis GEO + heartbeat population.
2. **Full E2E Workflows (`EndToEndWorkflowsIT`):**
   - Workflow A: full happy path (`eval/actors` -> `orders` -> `payments/initiate` -> signed `webhook` -> `ACCEPTED` -> `READY` -> async dispatch -> `offers` -> `accept` -> `location` -> live SSE `track` -> `PICKED_UP` -> `DELIVERED`).
   - Workflow B: first rider rejects/expires -> next rider offered -> first rider excluded -> second accepts.
   - Workflow C: all riders offline -> `EXHAUSTED` unassigned -> restore rider -> retry succeeds.
   - Workflow D: forged webhook rejected -> valid webhook succeeds -> duplicate replay has no side effects.
   - Workflow E: two customers isolated across `GET /api/orders/{id}`, SSE `/track`, and `POST /api/support/ask`.
3. **Extended Concurrency Audit:** Confirm existing `DispatchConcurrencyIT` (7 scenarios) + `OrderCreationAndIdempotencyIT` + `PaymentWebhookIdempotencyAndConcurrencyIT`, plus add concurrent rider location updates, concurrent `PICKED_UP` duplicate transition, and dispatch retry after transient failure.
4. **Live Simulator Run (`tools/simulator/simulate.py`):** 100 riders, 10 restaurants, 200 customers, 200 orders, 5s location updates, accept/reject/timeout simulation, SSE spot-check, actual p50/p95/p99 report saved to `reports/`.
5. **Security & Docker Verification:** `mvnw -B dependency:tree`, secret scan across working tree and git index, `docker build`, `docker compose up -d --wait`, `/actuator/health`, `/docs`, `/v3/api-docs`.
