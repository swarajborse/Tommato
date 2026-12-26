# Phase 9 — Independent Evaluator Audit (`docs/PHASE_9_EVALUATOR_AUDIT.md`)

**Audit Date:** 2026-12-26  
**Audited Role:** Independent Senior Backend Engineer / External Technical Evaluator  
**Repository:** `https://github.com/swarajborse/Tommato` (`e:\TTomato`, branch `main`)

> This audit captures the **initial state** before any Phase 9 code or documentation fixes, verified directly against source code, Git state, Maven output, and live environment checks rather than trusting prior phase completion reports.

---

## 1. Initial Evaluation Environment Inspection

| Item | Verified State |
|---|---|
| Local Git HEAD | `b737cbc` (`feat: add evaluation actor generation and simulator`) |
| Remote `origin/main` | `bfc0000` (Phase 7) — **`b737cbc` is NOT yet pushed** |
| Uncommitted working tree files | `docs/SECURITY_AUDIT.md`, `docs/SIMULATOR.md`, `src/test/java/com/tomato/eval/EndToEndWorkflowsIT.java`, `src/test/java/com/tomato/eval/ExtendedConcurrencyAuditIT.java` |
| Java / Maven | Eclipse Temurin JDK `21.0.12.1`, Maven Wrapper `3.9.16`, Python `3.12.10` |
| Local host services | `postgresql-x64-18` running on Windows; **no local Redis service** |
| **Docker Engine** | **NOT RUNNING** (`//./pipe/dockerDesktopLinuxEngine` unavailable) — blocks fresh Testcontainers ITs, Docker image build, Compose startup, `EXPLAIN ANALYZE` on fresh Postgres 16 container, and live simulator run |
| Unit tests (`.\mvnw.cmd -B test`) | Verified in this session: **`81 / 81` passed** (`0` failures, `0` errors, `0` skips) |
| Test compilation (`.\mvnw.cmd -B test-compile`) | Verified in this session: **63 test source files compile cleanly** |
| Integration tests / Docker / Simulator | **NOT VERIFIED in this Phase 9 session** because Docker Desktop is stopped (Phase 7 ITs `62/62` are historical, recorded in `docs/PHASE_7_IMPLEMENTATION.md`, not re-run after Phase 8 code changes) |
| Cloud Deployment | **NOT DEPLOYED / UNVERIFIED** (no public URL or cloud credentials configured) |

---

## 2. Static Code Review Findings (Verified from Source)

Static scan (`git grep` on `src/main/`) confirmed zero `System.out`, zero `printStackTrace`, zero `TODO`/`FIXME`/`HACK`, and zero hardcoded `whsec_` secrets (only the leak-detection regex in `SupportGroundingGuard.java:22`). Two `synchronized` blocks exist, both strictly local single-instance concerns:
- `InMemoryTrackingRouter.java` (per-session `sendLock` for `SseEmitter` serialization and bounded admission check)
- `SupportRateLimiter.java` (per-user sliding-window deque)

### Concrete Engineering Findings

| ID | File & Method | Issue & Production Failure Mode | Severity | Recommended Action |
|---|---|---|---|---|
| **F-01** | `README.md`, `docker-compose.yml` | **Clean-start evaluator failure:** `docker-compose.yml` defaults `SPRING_PROFILES_ACTIVE=prod` while leaving `ADMIN_EMAIL` / `ADMIN_PASSWORD` optional (`:-`). Following `README.md`'s `docker compose up --build -d` without setting both crashes `StartupSecretsValidator` at boot. In addition, `README.md` omits Phase 8 completely (`POST /api/eval/actors`, `EVAL_ENABLED=true`, `tools/simulator/simulate.py`, `sign_webhook.py`, `docs/SIMULATOR.md`, `docs/SECURITY_AUDIT.md`, `docs/CHALLENGE_REQUIREMENTS.md`). | **P1** | Update `README.md` quickstart & env table; add clear Compose startup validation / docs and Phase 8 links. |
| **F-02** | `PaymentWebhookController` / `WebhookProcessingTxService.lockPaymentsForOrder` | **Evaluator workflow risk (`POST /api/payments/webhook`):** Returns HTTP `404` if no `PENDING` payment record exists first via `POST /api/payments/initiate`. This intentionally preserves Phase 3's security requirement ("missing payment records must never be considered successful"), so an evaluator sending `orders -> webhook` without `initiate` will fail unless documented prominently at the top of `README.md` and OpenAPI. | **P1** (Contract awareness) | Preserve Phase 3 security invariant; prominently document the exact `POST /api/payments/initiate` -> `POST /api/payments/webhook` sequence in `README.md`, OpenAPI description, and `CHALLENGE_REQUIREMENTS.md`. |
| **F-03** | `InMemoryTrackingRouter.java:36` (`orderSequences`) & `InMemoryTrackingEventPublisher.java:37,76` (`lastBroadcastStatus`) | **Unbounded memory growth / coarse cache wipe:** `orderSequences` allocates an `AtomicLong` per order UUID and never evicts terminal (`DELIVERED`/`CANCELLED`) orders (~50k entries/day = unbounded heap growth). `lastBroadcastStatus` calls `.clear()` at 10,000 entries, wiping active orders' dedup state simultaneously. | **P2** | Evict terminal order entries from `lastBroadcastStatus` and `orderSequences` cleanly (with bounded max-size eviction using a bounded FIFO/LRU map or scheduled prune) and add unit test. |
| **F-04** | `SupportRateLimiter.java:36-38` | **Coarse rate-limit reset:** Calls `requestWindows.clear()` when `size > 10_000`, resetting every active user's 1-minute sliding window simultaneously and allowing limit bypass under wide bursts. | **P2** | Prune only stale/empty user entries older than 60s instead of wiping active windows; add unit test. |
| **F-05** | `DispatchWorkerService.java:272-286` | **Potential multi-candidate deadlock on fallback:** Locks candidate riders in distance order rather than sorted UUID order while retaining locks on ineligible riders until TX end. PostgreSQL deadlock detection safely aborts one worker (retried via outbox), so data integrity holds, though retries add tail latency under contention. | **P2** | Document clearly (mitigated by Redis eligibility pre-filtering and outbox retry); avoid risky rewrite without Docker DB verification. |
| **F-06** | `AdminDispatchController.java:29-31` | **Controller directly injects repositories:** `AdminDispatchController` reads `DispatchWorkflowRepository`, `DispatchOfferRepository`, and `DispatchHistoryRepository` instead of delegating to a service (`DispatchQueryService`), violating the modular-monolith layer rule. | **P2** | Keep deferred unless small safe refactor is covered by existing ITs when Docker is back (do not make untested edits). |
| **F-07** | `ApiResponse<T>` envelope across endpoints | **Envelope difference vs flat prompt examples:** All endpoints wrap JSON in `{ "success": true, "data": { ... }, "timestamp": "..." }` per Phase 1 Section 8 (`data.id`, `data.status`, `data.total`, `data.offers[]`, `data.{riders,restaurants,customers}`). Consistent repo-wide, but external evaluators expecting flat top-level fields must read `data.*`. | **P1** (Contract note) | Do **not** break Phase 1–7 contracts and 140+ tests silently; document exact response schemas explicitly in `README.md` and `CHALLENGE_REQUIREMENTS.md`. |
| **F-08** | Live verification gap | **Docker-dependent checks blocked:** Testcontainers (`EvalActorsDisabledIT`, `EvalActorsEnabledIT`, `EndToEndWorkflowsIT`, `ExtendedConcurrencyAuditIT`, `OpenApiAndSwaggerIT`, plus Phase 1–7 regressions), `docker build`, `docker compose up`, `EXPLAIN ANALYZE`, and live 100-rider/200-order simulator execution could not be executed in this session because Docker Desktop is not running. | **P0** (Verification blocker) | Must start Docker Desktop and execute every check before claiming submission readiness. |
| **F-09** | Single-instance architecture / missing cloud deploy | `InMemoryTrackingRouter` (SSE) and `SupportRateLimiter` are single-JVM only; no cloud deployment URL exists; automated CVE DB scan (Trivy/OWASP) not installed; no CORS allowlist; no auth/order rate limiting; provisional client-supplied `unit_price`. | **P2** | Disclose honestly in final submission report & `CHALLENGE_REQUIREMENTS.md`. |
| **F-10** | Unpushed Phase 8 Commit 1 & uncommitted Phase 8 files | `b737cbc` is only local; `EndToEndWorkflowsIT.java`, `ExtendedConcurrencyAuditIT.java`, `SECURITY_AUDIT.md`, and `SIMULATOR.md` are untracked. | **P1** | Test when Docker is up, finalize docs, commit cleanly, and push to `origin/main`. |

---

## 3. Required API Contract Audit (Code-Verified)

| Method & Path | Implemented? | Envelope / Fields Verified | Live HTTP Verified in Phase 9? |
|---|---|---|---|
| `POST /api/orders` | Yes (`OrderController`) | `ApiResponse<{id, status, total, ...}>`, requires `Idempotency-Key` | Pending Docker |
| `POST /api/orders/{id}/status` | Yes (`OrderController`) | Role/owner/payment/state checks, `409` invalid transitions | Pending Docker |
| `POST /api/riders/{id}/location` | Yes (`RiderLocationController`) | `lat`, `lng`, optional `accuracy`, `timestamp`; Redis Lua atomic | Pending Docker |
| `POST /api/riders/{id}/offers/{offerId}/accept` | Yes (`RiderOfferController`) | Row locks + expiry + capacity checks | Pending Docker |
| `GET /api/orders/{id}` | Yes (`OrderController`) | Owning customer/restaurant, assigned rider, admin | Pending Docker |
| `GET /api/orders/{id}/track` | Yes (`OrderTrackingController`) | `text/event-stream`, pre-stream JSON errors, `Last-Event-ID` | Pending Docker |
| `POST /api/eval/actors` | Yes (`EvalController`) | Feature-flagged (`EVAL_ENABLED=false` -> `404` pre-validation) | Unit test only; IT pending Docker |
| `GET /api/riders/{id}/offers` | Yes (`RiderOfferController`) | `ApiResponse<{offers: [{offer_id, order_id, ...}]}>` | Pending Docker |
| `POST /api/payments/webhook` | Yes (`PaymentWebhookController`) | Raw `byte[]`, `X-Signature`, constant-time HMAC, requires `PENDING` payment | Pending Docker |
| `POST /api/support/ask` | Yes (`SupportController`) | 5 service-backed tools, grounding regex guard, fallback | Pending Docker |
| `GET /docs` | Yes (Springdoc `2.8.13`) | Redirects to `/swagger-ui/index.html`; JSON at `/v3/api-docs` | Pending Docker |

---

## 4. Scalability & Index Audit (Schema-Verified from `V1`–`V5`)

Indexes confirmed present in Flyway migrations:
- `users`: `uq_users_email`, `uq_users_email_lower`, `idx_users_role_active`
- `restaurants`: `idx_restaurants_active`, `idx_restaurants_active_location`
- `riders`: `idx_riders_active_capacity`, `idx_riders_dispatch_pool`
- `orders`: `idx_orders_customer_id`, `idx_orders_restaurant_id`, `idx_orders_status`, `idx_orders_created_at`, `idx_orders_restaurant_status_created`, `idx_orders_assigned_rider_status` (partial), `uq_orders_customer_idempotency`
- `order_items`: `idx_order_items_order_id`
- `order_status_history`: `idx_order_status_history_order_created`
- `order_idempotency`: `uq_order_idempotency_customer_key`, `idx_order_idempotency_order_id`
- `payments`: `idx_payments_order_id`, `uq_payments_order_succeeded` (partial), `uq_payments_provider_payment_id` (partial)
- `payment_webhook_events`: `uq_payment_webhook_events_provider_event_id`, `idx_webhook_events_status_received`
- `dispatch_workflows`: `uq_dispatch_workflows_order`, `idx_dispatch_workflows_status_retry`
- `dispatch_offers`: `uq_dispatch_offers_workflow_attempt`, `uq_dispatch_offers_one_pending_per_order` (partial), `uq_dispatch_offers_one_accepted_per_order` (partial), `idx_dispatch_offers_rider_status_expires`, `idx_dispatch_offers_pending_expires` (partial)
- `dispatch_outbox_events`: `uq_dispatch_outbox_dedupe_key`, `idx_dispatch_outbox_poll`
- `dispatch_history`: `idx_dispatch_history_order_created`

**Hot-path verification:**
- 100 riders x 12 pings/min = 20 pings/sec (`1,728,000/day`): `RiderLocationService` performs 1 short read-only PG lookup + 1 atomic Redis Lua call (`GEOADD` + `ZADD` + `HSET`), writing to PG **only** when availability status transitions (`OFFLINE -> AVAILABLE`).
- Dispatch candidate lookup uses Redis 7 `GEOSEARCH`, never scanning PostgreSQL `riders`.
- **`EXPLAIN ANALYZE` status:** Pending Docker PostgreSQL 16 startup (cannot run reliably against an empty local PostgreSQL 18 instance without Flyway schema).

---

## 5. Strict Preliminary Evaluation Rubric (Honest Pre-Docker Estimate)

*Do not treat unverified items as full marks. Estimates reflect current verified state with Docker stopped.*

| Evaluation Area | Max | Est. Score | Basis & Deduction |
|---|---:|---:|---|
| API and authentication | 10 | **8** | Strong JWT/RBAC/BCrypt/eval module; `-1` envelope mismatch risk (`ApiResponse<T>` vs flat), `-1` eval IT & fresh HTTP verification pending Docker. |
| Order state machine & idempotency | 15 | **13** | Solid `V2`, `BigDecimal`, row locks, SHA-256 hash; `-1` provisional client-supplied pricing, `-1` fresh IT pending Docker. |
| Rider location | 10 | **8** | Atomic Redis 7 Lua + clock-driven offline detection; `-2` fresh Redis Testcontainers & 100-rider live load verification pending Docker. |
| Concurrency-safe dispatch | 20 | **15** | Strong outbox + `SKIP LOCKED` + partial unique indexes + global lock order; `-2` multi-candidate fallback lock order (`F-05`), `-3` `DispatchConcurrencyIT` + `ExtendedConcurrencyAuditIT` + live simulator pending Docker. |
| Real-time tracking | 15 | **10** | Clean after-commit SSE + Haversine ETA + isolation; `-2` unbounded `orderSequences` / coarse `lastBroadcastStatus` clear (`F-03`), `-1` single-instance in-memory broker, `-2` fresh E2E SSE run pending Docker. |
| Payment webhook | 10 | **8** | Raw-body constant-time HMAC + replay + durable idempotency; `-1` requires `POST /api/payments/initiate` first (`F-02`), `-1` fresh webhook IT pending Docker. |
| AI support | 10 | **8** | 5 service-backed tools + regex grounding guard + injection handling + deterministic delay analysis; `-1` live external commercial LLM untested (mock/fallback only), `-1` coarse rate-limit clear (`F-04`). |
| Engineering quality | 10 | **7** | Clean modular monolith, Flyway `V1`–`V5`, zero secrets; `-1` README/Compose clean-start trap (`F-01`), `-1` `AdminDispatchController` repo injection (`F-06`), `-1` no CVE scan tool. |
| **Core Total** | **100** | **77** | **Preliminary only** — rises significantly once P1/P2 fixes land and Docker verification + simulator complete. |
| Bonus features | +30 | **+10** | Eval harness (`POST /api/eval/actors`), Python simulator & signer, Micrometer metrics, OpenAPI `/docs`, delay analysis API, audit log table. |

*(Official evaluator scoring may differ; no external cloud deployment exists.)*
