# Phase 10 Verification Report (`docs/PHASE_10_VERIFICATION.md`)

**Verification Date:** 2026-12-26
**Repository:** `https://github.com/swarajborse/Tommato` (`E:\TTomato`, branch `main`)
**Verdict:** **LOCAL DOCKER, FULL MAVEN SUITE, LIVE HTTP/SSE/AI & SIMULATOR VERIFIED** *(cloud deployment remains `NOT DEPLOYED`)*

---

## 1. Environment Details (Verified)

| Component | Measured Version / Spec |
|---|---|
| Host / OS | Windows 11 (`windows/amd64`), local `postgresql-x64-18` running on `5432` |
| Java (host / container) | Eclipse Temurin JDK `21.0.12.1` (host) / `21.0.13.1` (container `eclipse-temurin:21-jre-alpine`) |
| Maven Wrapper | `3.9.16` |
| Python | `3.12.10` |
| Docker Desktop / Engine | `4.86.0 (236216)` / Engine `29.7.2` (`API 1.55`, Linux VM `12` CPUs, `~3.69 GiB` RAM) |
| Docker Compose | `v5.3.1` |
| PostgreSQL container | `postgres:16-alpine` (`PostgreSQL 16.16`, mapped to host `55432`) |
| Redis container | `redis:7-alpine` (`Redis 7.4.11`, mapped to host `56379`) |
| Backend container | `ttomato-app` (`SPRING_PROFILES_ACTIVE=prod`, non-root `tomato` user, mapped to host `18080` because host port `8080` was occupied) |

---

## 2. Maven Full Verification Suite (`.\mvnw.cmd -B clean verify`)

Four genuine **test-isolation / clock-boundary** issues surfaced when executing the full 31-suite Testcontainers run in a single JVM and were fixed without altering production behavior or disabling any test:
1. **`EndToEndWorkflowsIT` & `ExtendedConcurrencyAuditIT`:** `cleanup()` called `userRepository.deleteAll()`, deleting the shared bootstrapped `ADMIN` user (`TEST_ADMIN_EMAIL`) needed by `OrderAuthorizationIT` and `OrderCreationAndIdempotencyIT`. Fixed to delete only non-admin users (`WHERE LOWER(email) <> LOWER(?)`).
2. **`ExtendedConcurrencyAuditIT.shouldRecoverAndDispatchOrderAfterExpiredWorkerLease`:** Cached Spring contexts left background `DispatchWorkerScheduler` threads active (`scheduling-1`), processing `PENDING` outbox rows before the test could update them to expired `PROCESSING` leases. Fixed to clear the offer, reset `workflow` to `PENDING`/`attempt=0`, set `PROCESSING` with `locked_until = now - 5s`, and assert recovery via `Awaitility` (`PROCESSED` + exactly `1` offer).
3. **`PaymentWebhookSecurityIT`:** `futureTs = now + 301L` rolled to `300s` (inside tolerance) when the wall clock ticked 1s across 5 earlier MockMvc calls. Fixed to refresh `Instant.now().getEpochSecond() + 305L`.
4. **`src/test/resources/application-test.yml`:** Added `tomato.rider.location.offline-monitor-enabled: false` so background real-clock (`2026-12-26`) sweeps in cached IT contexts never evict controllable-clock (`2026-12-24`) test riders in `RiderOfflineDetectionIT` (production remains enabled by default; `RiderOfflineDetectionIT` still tests `detectAndMarkOfflineRiders()` directly).

### Final Clean Verify Result (`BUILD SUCCESS`, `01:54 min`)
| Suite | Total | Passed | Failed | Errors | Skipped | Status |
|---|---:|---:|---:|---:|---:|---|
| Unit tests (Surefire) | 83 | 83 | 0 | 0 | 0 | **VERIFIED** |
| Integration / Concurrency / E2E tests (Failsafe, PG 16 + Redis 7 Testcontainers) | 73 | 73 | 0 | 0 | 0 | **VERIFIED** |
| **Grand Total** | **156** | **156** | **0** | **0** | **0** | **VERIFIED** |

---

## 3. Clean Docker Compose Verification

| Check | Result | Status |
|---|---|---|
| `docker compose config --quiet` | Exit `0` (with ephemeral shell env vars; no `.env` committed) | **VERIFIED** |
| `docker compose build --no-cache` | `Image ttomato-app Built` (`8m20s` clean build including fresh Maven repo download) | **VERIFIED** |
| `docker compose up -d --wait` | All 3 services `healthy`: `tomato-live-postgres` (`55432`), `tomato-live-redis` (`56379`), `tomato-live-api` (`18080`, `prod` profile, started in `13.246s`) | **VERIFIED** |
| Flyway migrations | Applied `V1`–`V5` cleanly on empty schema (`0.332s`), Hibernate validated schema | **VERIFIED** |
| Startup secrets / admin bootstrap | `StartupSecretsValidator` logged `WARN` for `EVAL_ENABLED=true`; `AdminBootstrapService` created initial `ADMIN` | **VERIFIED** |
| Live offline eviction sweep (`Redis`) | After idle >60s post-simulator, `ZCARD tomato:riders:geo` returned **`0`** (confirming `RiderOfflineMonitor` automatically evicted all idle riders) | **VERIFIED** |
| Secret leak scan on `docker compose logs app` & `reports/*` | **`0`** hits matching webhook secret, JWT secret, admin password, or DB password | **VERIFIED** |
| Runtime resource snapshot (post-simulator) | `api`: `0.57% CPU / 598.5 MiB`, `redis`: `0.36% CPU / 8.5 MiB`, `postgres`: `0.13% CPU / 142.2 MiB` | **VERIFIED** |

*(Note: `PAYMENT_WEBHOOK_SECRET` matching the evaluator requirement was passed exclusively via process env, never written to Git.)*

---

## 4. Live HTTP, SSE & AI Support Verification (`http://localhost:18080`)

Executed end-to-end against the running `prod`-profile Docker Compose stack (`verify_phase10_live.py`):
- `GET /actuator/health` -> `200 UP` (**VERIFIED**)
- `GET /v3/api-docs` -> `200` (`29` documented paths including `/api/eval/actors`) (**VERIFIED**)
- `GET /docs` -> `200` Swagger UI HTML (**VERIFIED**)
- `POST /api/auth/login` (bootstrapped admin) -> `200` (**VERIFIED**)
- `POST /api/eval/actors` (`3` riders, `1` restaurant, `2` customers, `capacity=2`) -> `200`, zero password fields, real HS256 JWTs authenticated on `GET /api/auth/me` for all roles (**VERIFIED**)
- `POST /api/orders` (`201`, total `500.00`), identical `Idempotency-Key` replay (`201`, same UUID), conflicting payload (`409`), cross-customer `GET` (`404`) (**VERIFIED**)
- `POST /api/payments/webhook` -> unpaid accept `409`, wrong secret `401`, expired timestamp `401`, tampered raw body `401`, wrong amount `400`, event-ID payload conflict `409` (`WEBHOOK_PAYLOAD_CONFLICT`), valid `200 duplicate=False`, duplicate replay `200 duplicate=True` (**VERIFIED**)
- `POST /api/orders/{id}/status (READY)` -> `200` in **`73.8 ms`** (non-blocking async dispatch) (**VERIFIED**)
- `GET /api/riders/{id}/offers` -> `POST .../accept` -> `POST /api/riders/{id}/location` -> `PICKED_UP` -> `DELIVERED` (**VERIFIED**)
- `GET /api/orders/{id}/track` (SSE): pre-stream isolation (`otherCustomer=404`, `rider=403`), **15 live events** delivered with `errors=[]`: `snapshot`, `heartbeat`, `order_status` (`ACCEPTED`), `order_status` (`READY`), `rider_assigned`, `rider_location`, `eta_update`, `rider_location`, `eta_update`, `order_status` (`PICKED_UP`), `eta_update`, `rider_location`, `eta_update`, `order_status` (`DELIVERED`), `order_delivered` (**VERIFIED**)
- `POST /api/support/ask`: verified `"Where is my order?"` (`ORDER_LOCATION`), `"Why is my order late?"` (`DELAY_REASON`, all 6 tools), `"Has my rider been assigned?"` (`ORDER_STATUS` + `dispatch_history`), `"What is my current ETA?"` (`ETA_QUERY`, `eta=9 min`), prompt-injection bypassed to `DETERMINISTIC_FALLBACK` with warning, wrong-customer `404`, unknown order `404` (**VERIFIED**)
- `GET /api/admin/orders/{id}/delay-analysis`: `200` (`UNKNOWN` on normal progressing order) (**VERIFIED**)
- Live external commercial LLM provider: **NOT VERIFIED** (`AI_ENABLED=false` deterministic fallback used; `OpenAiCompatibleLlmClient` verified against local mock HTTP server in unit tests).

---

## 5. Simulator Execution Results (`reports/sim_report_20261226_110841.*`)

Executed [simulate.py](../tools/simulator/simulate.py) (`100` riders `capacity=2`, `10` restaurants, `200` customers, `200` orders, `location_interval=5.0s`, `concurrency=16`, `reject_rate=0.10`, `timeout_rate=0.05`, `sse_samples=5`, `seed=42`) against `http://localhost:18080`:

| Metric | Actual Value |
|---|---|
| Simulation duration | `54.28 s` |
| Orders created / delivered / failed | **`200 / 200 / 0`** (`3.684` orders/s) |
| Total HTTP requests / failed | **`7,435 / 0`** (`0.00%` error rate) |
| Location updates sent / failed | **`1,500 / 0`** (`27.633 /s`) |
| SSE spot-check streams / events | `5 / 79` |
| Overall HTTP latency (p50 / p95 / p99) | `82.02 / 527.62 / 749.14 ms` |
| `READY` HTTP latency (p50 / p95 / p99) | `328.73 / 743.21 / 823.32 ms` |
| `READY -> first offer` (p50 / p95 / p99) | `2102.0 / 3687.0 / 3924.03 ms` (`n=200`) |
| `READY -> assignment` (p50 / p95 / p99) | `3015.0 / 32424.35 / 33047.47 ms` (`n=200`, tail reflects real 30s timeout cascades) |
| Offers (PG verified): accepted / rejected / expired | `200 / 19 / 15` (sim saw `5` disappear + `10` HTTP `409 OFFER_EXPIRED` on `accept` = `15`) |
| Duplicate accepted / pending offers (PG verified) | **`0 / 0`** |
| Capacity violations (PG verified) | **`0`** |
| Unreleased delivered orders (PG verified) | **`0`** |

> **Scope Disclaimer:** A 200-order local single-instance run validates end-to-end correctness and latency under controlled load; it does **not** prove sustained 50,000 orders/day peak production capacity across multi-replica deployments.

---

## 6. PostgreSQL `EXPLAIN ANALYZE` Results (`203` orders, `235` offers)

All 6 hot queries used index plans (no primary-table sequential scans):

| Query | Plan / Index Used | Execution Time |
|---|---|---:|
| Customer order lookup | `Index Scan using idx_orders_customer_id` | `0.153 ms` |
| Restaurant pending orders | `Index Scan using idx_orders_status` | `0.124 ms` |
| Pending dispatch outbox | `BitmapOr` -> `Bitmap Index Scan on idx_dispatch_outbox_poll` | `0.067 ms` |
| Rider pending offers | `Index Scan using uq_dispatch_offers_one_pending_per_order` | `0.056 ms` |
| Payment webhook event lookup | `Index Scan using uq_payment_webhook_events_provider_event_id` | `0.080 ms` |
| Order idempotency lookup | `Index Scan using uq_order_idempotency_customer_key` | `0.179 ms` |

*(No unnecessary index additions made; note at 203 rows with `0` remaining `READY` orders, PG prefers `idx_orders_status` over `idx_orders_restaurant_status_created` — expected planner selectivity.)*

---

## 7. Cloud Deployment Status

- **Local Docker Compose (`prod` profile):** **VERIFIED**
- **Cloud Deployment:** **NOT DEPLOYED** (no cloud provider, credentials, or public URL configured; no paid infrastructure provisioned)
