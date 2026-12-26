# Phase 9 Fix Plan (`docs/PHASE_9_FIX_PLAN.md`)

Prioritized remediation plan derived strictly from [PHASE_9_EVALUATOR_AUDIT.md](file:///e:/TTomato/docs/PHASE_9_EVALUATOR_AUDIT.md).

## Priority Legend
- **P0 — Critical:** Challenge cannot run or verification is blocked.
- **P1 — High:** Likely to cause significant evaluation confusion or lost points.
- **P2 — Medium:** Reliability, memory-safety, security, or architectural layer issue.
- **P3 — Low:** Optional polish.

## Action Table

| ID | Priority | Issue | Planned Fix | Status |
|---|---|---|---|---|
| **F-08** | **P0** | Docker Desktop stopped — blocks Testcontainers ITs, `docker build`, Compose startup, `EXPLAIN ANALYZE`, and live 100-rider/200-order simulator run | Ask user to start Docker Desktop; execute every blocked check cleanly before claiming submission readiness | Blocked on Docker Desktop |
| **F-01** | **P1** | `README.md` omits Phase 8 (`EVAL_ENABLED`, `POST /api/eval/actors`, simulator, security/req docs) & omits mandatory `ADMIN_EMAIL`/`ADMIN_PASSWORD` for default `prod` Compose startup | Update `README.md` quickstart, env table, Phase 8 section, Testcontainers note; add comment in `docker-compose.yml` | **Fixed** |
| **F-02** | **P1** | `POST /api/payments/webhook` rejects missing `PENDING` payment (`404` per Phase 3 security rule) | Keep security rule intact; document `POST /api/payments/initiate` -> `POST /api/payments/webhook` prominently in `README.md`, OpenAPI `PaymentWebhookController`, and `CHALLENGE_REQUIREMENTS.md` | **Fixed (Documented)** |
| **F-07** | **P1** | `ApiResponse<T>` envelope wraps responses in `data.*` rather than flat top-level fields | Keep consistent repository-wide envelope (do not break Phase 1–7 contracts/tests); document exact response payloads explicitly in `README.md` and `CHALLENGE_REQUIREMENTS.md` | **Fixed (Documented)** |
| **F-10** | **P1** | Unpushed `b737cbc` & untracked Phase 8 files | Commit cleanly and push to `origin/main` (re-test ITs once Docker runs) | **In progress** |
| **F-03** | **P2** | `InMemoryTrackingRouter.orderSequences` unbounded growth & `InMemoryTrackingEventPublisher.lastBroadcastStatus` coarse `.clear()` wipe | Evict terminal order entries + cap idle sequence entries safely; switch `lastBroadcastStatus` to bounded LRU map; add unit tests | **Fixed** (unit tested) |
| **F-04** | **P2** | `SupportRateLimiter` wipes all active users' sliding windows when `size > 10_000` | Prune only expired/empty user windows instead of `.clear()`; add unit test | **Fixed** (unit tested) |
| **F-06** | **P2** | `AdminDispatchController` injects repositories directly instead of calling `DispatchQueryService` | Move read-only dispatch order state mapping into `DispatchQueryService` | **Fixed** |
| **F-05** | **P2** | `DispatchWorkerService` locks fallback candidates in distance order rather than sorted UUID order | Deferred (PostgreSQL deadlock detection + outbox retry keeps correctness safe; avoid risky lock rewrite without live PG concurrency verification) | Deferred / Documented |
| **F-09** | **P2/P3** | Single-instance SSE/rate limiter, no cloud URL, no CVE scanner CLI, no CORS allowlist, provisional client pricing, single webhook secret | Document honestly as remaining limitations in `FINAL_SUBMISSION_REPORT.md` & `CHALLENGE_REQUIREMENTS.md` | Documented |
