# Phase 10 Verification Report (`docs/PHASE_10_VERIFICATION.md`)

**Verification Date:** 2026-12-26  
**Repository:** `https://github.com/swarajborse/Tommato` (`E:\TTomato`, branch `main`)

---

## 1. Starting Repository State (Verified)

| Check | Result | Status |
|---|---|---|
| `git status --short` | Clean working tree at start | **VERIFIED** |
| Local `HEAD` | `9692a8e` (`docs: add final evaluator audit and submission report`) | **VERIFIED** |
| Remote `origin` | `https://github.com/swarajborse/Tommato.git` | **VERIFIED** |
| Remote `origin/main` | `9692a8ece03be6b62d884ecc11b0e4b9db172003` (in sync with local `HEAD`) | **VERIFIED** |
| Existing `.env` file | `False` (no committed secrets; none overwritten) | **VERIFIED** |
| `reports/` directory | Does not exist yet (no simulator run executed) | **VERIFIED** |
| `tools/simulator/` | `simulate.py` (`36,311` bytes), `sign_webhook.py` (`2,229` bytes) | **VERIFIED** |
| Integration test classes | 31 `*IT.java` suites (plus `BasePostgresIT`) inspected under `src/test/java/` | **VERIFIED** |

---

## 2. Docker & Non-Docker Environment Checks

| Check | Command / Evidence | Status |
|---|---|---|
| Docker CLI version | `Client: 29.7.2`, `API version: 1.55`, `Context: desktop-linux` | **VERIFIED** |
| Docker Compose version | `Docker Compose version v5.3.1` | **VERIFIED** |
| Docker Compose schema validation | `docker compose config --quiet` (with ephemeral test env vars in shell) -> exit `0` | **VERIFIED** |
| Docker Engine daemon | `failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine` — WSL distro `docker-desktop` is `Stopped` | **BLOCKED** |
| Python webhook signer check | `sign_webhook.sign_raw_body(...)` output matched independent `hmac.new(..., sha256)` digest byte-for-byte | **VERIFIED** |
| Cross-IT state isolation fix | Inspection caught missing cleanup in `EvalActorsEnabledIT` (which shares static `POSTGRES` & `REDIS` Testcontainers across suites); added `@BeforeEach`/`@AfterEach` cleanup deleting eval rows & Redis keys | **VERIFIED (compiled/unit-tested; IT run blocked on Docker)** |

---

## 3. Docker-Dependent Verification Tasks

Per Phase 10 non-negotiable rules, **none** of the following were bypassed, mocked, or falsely marked passed:

| Verification Task | Reason | Status |
|---|---|---|
| `.\mvnw.cmd -B clean verify` (all unit + 31 PostgreSQL 16 / Redis 7 Testcontainers ITs, including `EvalActorsDisabledIT`, `EvalActorsEnabledIT`, `EndToEndWorkflowsIT`, `ExtendedConcurrencyAuditIT`, `DispatchConcurrencyIT`, `OpenApiAndSwaggerIT`) | Docker Desktop engine is stopped (`docker-desktop` WSL distro `Stopped`) | **BLOCKED** |
| `docker compose build --no-cache` & `docker compose up -d` | Docker Desktop engine is stopped | **BLOCKED** |
| Live HTTP verification (`/actuator/health`, `/docs`, `/v3/api-docs`, `/api/eval/actors`, orders, payments, dispatch, offers, SSE, AI support) | Backend container/dependencies cannot start without Docker (no local Redis installed) | **BLOCKED** |
| Python load simulator (`100` riders, `10` restaurants, `200` customers, `200` orders -> `reports/`) | Live backend + Redis unavailable | **BLOCKED** |
| PostgreSQL `EXPLAIN ANALYZE` query plan checks | No running Flyway-migrated PostgreSQL 16 target container | **BLOCKED** |
| Live dispatch concurrency / `F-05` deadlock observation | Requires PostgreSQL 16 + Redis 7 Testcontainers | **BLOCKED** |
| Cloud deployment verification | No cloud provider, credentials, or deployment URL configured | **NOT DEPLOYED** |

---

## 4. Exact Runbook Once Docker Desktop Is Started

Run these commands from `E:\TTomato` after starting Docker Desktop (without committing `.env` or secrets):

1. Full Maven suite:
   ```powershell
   .\mvnw.cmd -B clean verify
   ```
2. Local-only Compose verification (`POSTGRES_PORT=55432` and `REDIS_PORT=56379` avoid colliding with local Windows `postgresql-x64-18` on `5432`):
   ```powershell
   $env:POSTGRES_PORT="55432"; $env:REDIS_PORT="56379"
   $env:POSTGRES_PASSWORD="<local-password>"
   $env:JWT_SECRET="<at-least-32-char-secret>"
   $env:PAYMENT_WEBHOOK_SECRET="whsec_aiopen_r2_test"
   $env:ADMIN_EMAIL="admin@local.test"; $env:ADMIN_PASSWORD="<strong-admin-password>"
   $env:EVAL_ENABLED="true"
   docker compose build --no-cache
   docker compose up -d --wait
   docker compose ps
   docker compose logs --tail=200
   ```
3. Health / OpenAPI / Eval / Order / Webhook / SSE / Support HTTP checks (`http://localhost:8080/...`)
4. Load simulator (`100` riders, `200` orders -> writes timestamped JSON + Markdown report to `reports/`):
   ```powershell
   python tools/simulator/simulate.py --base-url http://localhost:8080 --riders 100 --restaurants 10 --customers 200 --orders 200 --rider-capacity 2 --location-interval 5 --concurrency 16 --seed 42
   ```
5. `EXPLAIN ANALYZE` inside `tomato-live-postgres` on customer orders, restaurant pending orders, dispatch outbox, rider offers, webhook event lookup, and idempotency key lookup.
6. Re-run `docs/CHALLENGE_REQUIREMENTS.md` and `docs/FINAL_SUBMISSION_REPORT.md` status updates with actual measured outputs only.
