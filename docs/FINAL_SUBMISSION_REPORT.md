# Tomato Live — Final Submission Report (`docs/FINAL_SUBMISSION_REPORT.md`)

**Report Date:** 2026-12-26  
**Repository:** `https://github.com/swarajborse/Tommato` (`main`)  
**Verdict:** **NOT READY FOR SUBMISSION** *(code & unit tests are clean, but Docker Desktop is stopped — fresh Testcontainers ITs, `docker build`, clean Compose startup, `EXPLAIN ANALYZE`, and live 100-rider/200-order simulator execution remain unverified)*

---

## 1. Project Overview

Tomato Live is a package-by-feature modular monolith food delivery backend targeting **50,000 orders/day** in a single city, built across Phases 1–9 with strict separation between HTTP controllers, application services, repositories, and DTOs.

## 2. Final Architecture

See [docs/ARCHITECTURE.md](ARCHITECTURE.md) (mirrored in [ARCHITECTURE.md](../ARCHITECTURE.md)). Core pipeline:
- Spring Security stateless HS256 JWT + RBAC (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`)
- Order creation (`BigDecimal` server pricing, SHA-256 `Idempotency-Key`, row-locked state machine)
- Payment initiation + raw-body constant-time HMAC-SHA256 webhook verification with replay & event-ID idempotency
- Redis 7 GEO location ingestion (`GEOADD`, `ZADD`, `HSET` via atomic Lua; zero PG write per steady-state 5s ping) + clock-driven 60s offline detection
- Transactional outbox async dispatch (`AFTER_COMMIT` `@Async` + `FOR UPDATE SKIP LOCKED` poller) with Redis `GEOSEARCH`, 30s offer timeout cascade, partial unique indexes, and global lock order (`orders -> dispatch_workflows -> dispatch_offers -> riders`)
- Bounded single-instance `SseEmitter` order tracking (`GET /api/orders/{id}/track`) with Haversine stage-aware ETA
- Read-only grounded AI support (`POST /api/support/ask`) with 5 service-backed tools, regex grounding guard, prompt-injection sanitization, deterministic fallback, and admin delay analysis
- Feature-flagged evaluation actor bootstrap (`POST /api/eval/actors`, `EVAL_ENABLED=false` default) + standalone Python 3 stdlib load simulator (`tools/simulator/simulate.py`)

## 3. Technology Stack

Java 21 (`21.0.12.1`), Spring Boot `3.5.7`, Maven Wrapper `3.9.16`, PostgreSQL 16 + Flyway (`11.7.2`, migrations `V1`–`V5`), Redis 7 + Lettuce (`6.6.0.RELEASE`), JJWT `0.12.7`, BCrypt, Springdoc OpenAPI `2.8.13` (`/docs`, `/v3/api-docs`), JUnit 5, Mockito, Testcontainers (PostgreSQL 16 + Redis 7), Micrometer Actuator, Python `3.12.10` (simulator & signer).

## 4. Required API Coverage

| Method & Path | Implemented | Contract Notes |
|---|---|---|
| `POST /api/orders` | Yes | Wrapped in `ApiResponse<T>` (`data.id`, `data.status`, `data.total`); requires `Idempotency-Key` |
| `POST /api/orders/{id}/status` | Yes | Enforces lifecycle, role permissions, payment eligibility, row lock |
| `POST /api/riders/{id}/location` | Yes | `RIDER` own ID or `ADMIN`; atomic Redis Lua |
| `POST /api/riders/{id}/offers/{offerId}/accept` | Yes | Atomic row locks, expiry & capacity checks |
| `GET /api/orders/{id}` | Yes | Owner/assigned-rider/admin access |
| `GET /api/orders/{id}/track` | Yes | `text/event-stream`, pre-stream JSON errors, `Last-Event-ID` snapshot recovery |
| `POST /api/eval/actors` | Yes | Disabled (`404` pre-validation) unless `EVAL_ENABLED=true` |
| `GET /api/riders/{id}/offers` | Yes | `data.offers[]` (`offer_id`, `order_id`, coordinates, expiration) |
| `POST /api/payments/webhook` | Yes | Raw-body HMAC-SHA256; requires `POST /api/payments/initiate` first (`404` if no `PENDING` payment) |
| `POST /api/support/ask` | Yes | Read-only grounded answers; fallback when LLM disabled/unavailable |
| `GET /docs` | Yes | Swagger UI redirect; OpenAPI JSON at `/v3/api-docs` |

## 5. Test Results (Verified Only)

- **Unit tests (`.\mvnw.cmd -B test`, Phase 9 post-fix):** **`83 / 83` passed** (`0` failures, `0` errors, `0` skips, `11.653s`).
- **Test compilation (`.\mvnw.cmd -B test-compile`):** All 63 test source files compiled cleanly.
- **Python syntax & HMAC signer check:** `tools/simulator/simulate.py` and `tools/simulator/sign_webhook.py` passed `py_compile`, and `sign_webhook.sign_raw_body(...)` matched an independent `hmac.new(..., sha256)` digest in Phase 10.
- **Docker Compose schema check:** `docker compose config --quiet` exited `0` in Phase 10 (with ephemeral shell env vars).
- **Phase 10 test isolation fix:** Added scoped `@BeforeEach`/`@AfterEach` cleanup in `EvalActorsEnabledIT` so eval actors and orders cannot leak into sibling ITs sharing static Testcontainers instances.
- **Integration / Concurrency / E2E tests (Testcontainers PostgreSQL 16 + Redis 7):** **BLOCKED in Phase 8/9/10** — Docker Desktop engine is stopped (`docker-desktop` WSL distro `Stopped`, `//./pipe/dockerDesktopLinuxEngine` unavailable). Historical Phase 7 run (`62/62` ITs) predates Phase 8 (`eval`), Phase 9 fixes, and Phase 10 test isolation fix. See [PHASE_10_VERIFICATION.md](PHASE_10_VERIFICATION.md).

## 6. Concurrency Guarantees

Enforced via PostgreSQL constraints and transactions (zero distributed Java `synchronized` locks):
- `orders` `(customer_id, idempotency_key)` + `order_idempotency` unique constraints (`V2`)
- `uq_payments_order_succeeded` + `uq_payment_webhook_events_provider_event_id` (`V3`)
- `CHECK (assigned_order_count <= capacity)` (`V4`)
- `uq_dispatch_offers_one_pending_per_order`, `uq_dispatch_offers_one_accepted_per_order`, `uq_dispatch_outbox_dedupe_key` (`V5`)
- Global write lock order: `orders -> dispatch_workflows -> dispatch_offers -> riders`
- Idempotent `orders.capacity_released` flag guarding single decrement
- **Residual note (`F-05`):** Fallback candidate rider locks in `DispatchWorkerService` follow distance order rather than sorted UUID order; PostgreSQL deadlock detection + outbox retry protects correctness.

## 7. Security Findings

See [docs/SECURITY_AUDIT.md](SECURITY_AUDIT.md). Verified static checks: zero committed `.env` files, zero `API_KEY` / private keys / hardcoded webhook secrets (`whsec_` matched only the leak-detection regex in `SupportGroundingGuard.java:22`), zero `System.out`/`printStackTrace`. Phase 9 hardened `SupportRateLimiter` (selective expired-window pruning), `InMemoryTrackingRouter`/`InMemoryTrackingEventPublisher` (bounded sequence/dedup caches), and `AdminDispatchController` (removed direct repository injection). Automated CVE database scanning (Trivy/OWASP) is not installed in this environment.

## 8. Performance Measurements

**No fresh Phase 8/9 benchmark or simulator report exists yet** because Docker Desktop is stopped (`reports/` is empty). Do **not** cite fabricated latency numbers or claim verified 50,000 orders/day peak throughput. Run `tools/simulator/simulate.py` once Docker Desktop is running to generate measured JSON + Markdown reports under `reports/`.

## 9. Deployment Status

**Unverified / Not Deployed.** No external cloud deployment target or URL is configured. Local `docker build` and `docker compose up --build -d` could not be executed while Docker Desktop is stopped. Note that `docker-compose.yml` defaults to `SPRING_PROFILES_ACTIVE=prod` and requires `POSTGRES_PASSWORD`, `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET`, `ADMIN_EMAIL`, and `ADMIN_PASSWORD`.

## 10. Known Limitations

1. Docker Desktop stopped in this environment -> fresh ITs, Docker build/Compose, `EXPLAIN ANALYZE`, and live 100-rider/200-order simulator run are unverified.
2. `POST /api/payments/webhook` requires `POST /api/payments/initiate` first (`404` on missing payment record).
3. All endpoints wrap responses in `ApiResponse<T>` (`data.*`) rather than flat top-level JSON.
4. `InMemoryTrackingRouter` (SSE) and `SupportRateLimiter` are single-instance only (no Redis Pub/Sub fan-out yet).
5. `OpenAiCompatibleLlmClient` tested only via embedded JDK `HttpServer` mock / deterministic fallback (no commercial LLM credentials configured).
6. Provisional client-supplied `unit_price` (no trusted restaurant menu catalogue).
7. Single active `PAYMENT_WEBHOOK_SECRET`, no explicit CORS allowlist, no auth/order rate limiting, no automated CVE scan tool.

## 11. Strict Estimated Score (Internal Engineering Estimate)

| Evaluation Area | Max | Est. Score | Reason |
|---|---:|---:|---|
| API and authentication | 10 | **8** | Clean JWT/RBAC/eval; `-1` envelope difference (`data.*`), `-1` fresh IT pending Docker |
| Order state machine & idempotency | 15 | **13** | Strong `V2`/locks/`BigDecimal`; `-1` provisional pricing, `-1` fresh IT pending Docker |
| Rider location | 10 | **8** | Atomic Redis Lua + 60s clock monitor; `-2` fresh Redis IT & load pending Docker |
| Concurrency-safe dispatch | 20 | **15** | Outbox + `SKIP LOCKED` + partial unique indexes; `-2` fallback lock order (`F-05`), `-3` fresh concurrency ITs & simulator pending Docker |
| Real-time tracking | 15 | **12** | After-commit SSE + ETA + Phase 9 leak fix (`F-03`); `-1` single-instance broker, `-2` fresh E2E SSE run pending Docker |
| Payment webhook | 10 | **8** | Constant-time HMAC + replay + idempotency; `-1` `initiate` precondition, `-1` fresh IT pending Docker |
| AI support | 10 | **9** | 5 service tools + regex guard + injection block + Phase 9 rate-limit fix (`F-04`); `-1` external commercial LLM untested |
| Engineering quality | 10 | **8** | Clean layers (`F-06` fixed), README/Compose fixed (`F-01`), zero secrets; `-1` no CVE scan, `-1` Docker/clean-start unverified |
| **Core Total** | **100** | **81** | *(Estimate pending live Docker verification)* |
| Bonus features | +30 | **+10** | Eval harness, Python simulator/signer, Micrometer, OpenAPI, delay analysis, webhook audit |

## 12. Final Readiness Assessment

**NOT READY FOR SUBMISSION** solely until Docker Desktop is started and the following succeed cleanly:
1. `.\mvnw.cmd -B clean verify` (full PostgreSQL 16 + Redis 7 Testcontainers suite including `EvalActors*IT`, `EndToEndWorkflowsIT`, `ExtendedConcurrencyAuditIT`)
2. `docker build` & `docker compose up -d --wait` (clean env, `/actuator/health`, `/docs`, `/v3/api-docs`)
3. `python tools/simulator/simulate.py` (100 riders, 200 orders -> committed real report under `reports/`)
4. `EXPLAIN ANALYZE` on hot PostgreSQL queries
5. Optional cloud deployment if the evaluator requires a live URL.
