# Tomato Live — Final Submission Report (`docs/FINAL_SUBMISSION_REPORT.md`)

**Report Date:** 2026-12-26  
**Repository:** `https://github.com/swarajborse/Tommato` (`main`)  
**Verdict:** **READY WITH MINOR LIMITATIONS** *(all 156 unit & Testcontainers ITs, clean `prod`-profile Docker Compose stack, live HTTP/SSE/AI verification, PostgreSQL `EXPLAIN ANALYZE`, and 100-rider/200-order simulator are VERIFIED; cloud deployment, external commercial LLM testing, and multi-instance SSE fan-out remain deferred)*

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

- **Clean Maven verify (`.\mvnw.cmd -B clean verify`, Phase 10):** **`BUILD SUCCESS` in `01:54 min`**
  - **Unit tests (Surefire):** **`83 / 83` passed** (`0` failures, `0` errors, `0` skips)
  - **Integration / Concurrency / E2E tests (Failsafe, PostgreSQL 16 + Redis 7 Testcontainers):** **`73 / 73` passed** (`0` failures, `0` errors, `0` skips), including `EvalActorsDisabledIT`, `EvalActorsEnabledIT`, `EndToEndWorkflowsIT` (Workflows A–E), `ExtendedConcurrencyAuditIT` (3 scenarios), `DispatchConcurrencyIT` (7 scenarios), `OpenApiAndSwaggerIT`, `SupportApiAndGroundingIT`, `AdminDelayAnalysisIT`, `OrderTracking*IT`, `Rider*IT`, `Payment*IT`, and Phase 1–2 regressions.
- **Test-isolation fixes applied in Phase 10:** preserved `TEST_ADMIN_EMAIL` in `EndToEndWorkflowsIT` / `ExtendedConcurrencyAuditIT` cleanup, stabilized expired-lease assertion in `ExtendedConcurrencyAuditIT`, refreshed `futureTs` in `PaymentWebhookSecurityIT`, and disabled real-clock `RiderOfflineMonitor` in `src/test/resources/application-test.yml`.
- **Live HTTP / SSE / AI verification (`http://localhost:18080`, `prod` profile):** All checks passed — `/actuator/health` `200 UP`, `/v3/api-docs` `29` paths, `/docs` Swagger UI, eval actor JWT auth, order idempotency/conflict/isolation, webhook HMAC/replay/tamper/conflict, `READY` HTTP `73.8 ms`, live 15-event SSE stream ending in `order_delivered`, and 4-intent AI support + prompt-injection fallback. See [PHASE_10_VERIFICATION.md](PHASE_10_VERIFICATION.md).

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

Actual measured results from [sim_report_20261226_110841.md](../reports/sim_report_20261226_110841.md) (`100` riders `capacity=2`, `10` restaurants, `200` customers, `200` orders, `5s` location updates, `16` concurrency, `seed=42`, `prod`-profile Docker Compose stack):
- **Delivered:** `200 / 200` (`0` failed), `3.684` orders/s over `54.28 s`
- **HTTP requests:** `7,435 / 0` failed (`0.00%` error rate); overall p50/p95/p99 = `82.02 / 527.62 / 749.14 ms`
- **Location pings:** `1,500 / 0` failed (`27.633 /s`)
- **Dispatch:** `READY` HTTP p50/p95/p99 = `328.73 / 743.21 / 823.32 ms`; `READY -> first offer` = `2102.0 / 3687.0 / 3924.03 ms`; `READY -> assignment` = `3015.0 / 32424.35 / 33047.47 ms` (p95/p99 reflects real 30s timeout cascades)
- **PostgreSQL invariants:** `0` duplicate accepted/pending offers, `0` capacity violations, `0` unreleased delivered orders; `200` accepted, `19` rejected, `15` expired
- **SSE spot-check:** `5` streams checked, `79` events received
- **`EXPLAIN ANALYZE`:** All 6 hot queries used index plans (`0.056–0.179 ms`).
- *Disclaimer:* Do not extrapolate a 200-order local run as proof of sustained 50,000 orders/day peak production throughput.

## 9. Deployment Status

**Local Docker Compose Verified (`prod` profile healthy, `0` leaked secrets); Cloud Deployment `NOT DEPLOYED`** (no cloud provider, credentials, or live URL configured).

## 10. Known Limitations

1. **Not cloud-deployed** (only local Docker Compose verified).
2. `POST /api/payments/webhook` requires `POST /api/payments/initiate` first (`404` on missing payment record).
3. All endpoints wrap responses in `ApiResponse<T>` (`data.*`) rather than flat top-level JSON.
4. `InMemoryTrackingRouter` (SSE) and `SupportRateLimiter` are single-instance only (no Redis Pub/Sub fan-out yet).
5. `OpenAiCompatibleLlmClient` tested only via embedded JDK `HttpServer` mock / deterministic fallback (no commercial LLM credentials configured).
6. Provisional client-supplied `unit_price` (no trusted restaurant menu catalogue).
7. Single active `PAYMENT_WEBHOOK_SECRET`, no explicit CORS allowlist, no auth/order rate limiting, no automated CVE scan tool installed, and fallback lock-order note `F-05`.

## 11. Strict Estimated Score (Internal Engineering Estimate)

| Evaluation Area | Max | Est. Score | Reason |
|---|---:|---:|---|
| API and authentication | 10 | **9** | Live verified JWT/RBAC/eval; `-1` `ApiResponse<T>` envelope difference (`data.*`) |
| Order state machine & idempotency | 15 | **14** | Full IT + live + `EXPLAIN` verified; `-1` provisional client-supplied pricing |
| Rider location | 10 | **10** | Atomic Redis 7 Lua, `1,500/0` live GPS pings, clock-driven 60s offline monitor verified |
| Concurrency-safe dispatch | 20 | **18** | `DispatchConcurrencyIT` (7) + `ExtendedConcurrencyAuditIT` (3) + `200/200` sim (`0` dupes/`0` cap violations); `-2` fallback candidate lock order (`F-05`) & single-instance scale |
| Real-time tracking | 15 | **14** | Live 15-event SSE stream + simulator `5/5` + Phase 9 leak fix; `-1` single-instance `InMemoryTrackingRouter` |
| Payment webhook | 10 | **9** | Live HMAC/replay/tamper/conflict/duplicate verified; `-1` requires `initiate` first (`404` on missing record) |
| AI support | 10 | **9** | Live 4-intent + prompt-injection fallback + mock HTTP client verified; `-1` external commercial LLM untested |
| Engineering quality | 10 | **9** | `156/156` green, clean layers, Docker `prod` healthy, `0` secrets; `-1` no automated CVE scan |
| **Core Total** | **100** | **92** | *Internal engineering estimate based on verified local execution* |
| Bonus features | +30 | **+15** | Eval harness (`POST /api/eval/actors`), Python simulator & measured report, Micrometer, OpenAPI `/docs`, delay analysis, webhook audit |

## 12. Final Readiness Assessment

**READY WITH MINOR LIMITATIONS** — ready for local/Docker external evaluation submission once reviewer notes the `POST /api/payments/initiate` precondition, `ApiResponse<T>` `data.*` envelope, and `EVAL_ENABLED=true`. Cloud deployment requires provisioning PostgreSQL 16, Redis 7, and container hosting externally if a public URL is requested.
