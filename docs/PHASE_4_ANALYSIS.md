# Phase 4 Repository Analysis & Design — Rider Management, Redis GEO, Location Ingestion & Offline Detection

## 1. Current Implementation Status

- **Baseline Verification (`.\mvnw.cmd -B verify`):** Passed cleanly on the Phase 1–3 codebase before any Phase 4 modifications:
  - **Surefire Unit Tests:** `45 / 45` passed (`0` failures, `0` errors, `0` skipped)
  - **Failsafe Integration Tests (PostgreSQL `16-alpine` Testcontainers):** `38 / 38` passed (`0` failures, `0` errors, `0` skipped)
- **Migrations Applied (`V1`–`V3`):**
  - `V1__initial_schema.sql`: `users`, `customers`, `restaurants`, `riders`
  - `V2__order_management.sql`: `orders`, `order_items`, `order_status_history`, `order_idempotency`
  - `V3__payment_management.sql`: `payments`, `payment_webhook_events`, `payment_webhook_attempts`
- **Redis Status:** Neither `pom.xml`, `application.yml`, nor `docker-compose.yml` currently configures Redis or Spring Data Redis. `TimeConfig` already exposes a single shared `Clock.systemUTC()` bean (`systemUtcClock`), which can be reused directly for authoritative server timestamps and deterministic offline-detection tests.

---

## 2. Existing Rider-Related Code (Reused & Extended)

- **Entity (`com.tomato.rider.entity.Rider`):**
  - Already persists `id` (UUID PK), `user` (unique `@OneToOne` -> `users.id` providing `name`, `email`, `phone`, `active`), `capacity` (`INTEGER > 0`, default `1`), `active` (`boolean`, default `true`), and `created_at` (`TIMESTAMPTZ`).
  - Does **not** yet model `assigned_order_count`, `availability_status` (`AVAILABLE`, `BUSY`, `OFFLINE`), `operationally_available`, `last_seen_at`, or `updated_at`.
- **Repository (`com.tomato.rider.repository.RiderRepository`):** Provides `findByUserId(UUID userId)`.
- **Service & Controller (`RiderService`, `RiderController`):**
  - `GET /api/riders/me` and `PUT /api/riders/me` (updates capacity, guarded by `RIDER` role).
  - Preserves existing contract while adding capacity validation against `assignedOrderCount`, extended profile fields, and operational availability toggles.
- **Security (`SecurityConfig`, `JwtAuthenticationFilter`):**
  - Currently restricts `/api/riders/**` to `ROLE_RIDER`. Will explicitly allow `POST /api/riders/*/location` for `hasAnyRole('RIDER', 'ADMIN')` with strict service-layer ownership checks (`RIDER` can only update their own `riderId`, blocking ID spoofing with `403 FORBIDDEN`).
  - `AdminService.updateUserActiveStatus` currently toggles `users.active` only; needs to synchronize `riders.active`, mark the rider `OFFLINE`, and evict them from Redis GEO/heartbeat indexes when a `RIDER` account is deactivated.

---

## 3. Required Changes

1. **PostgreSQL Additive Migration (`V4__rider_management_extensions.sql`):**
   - Add `assigned_order_count INTEGER NOT NULL DEFAULT 0`, `availability_status VARCHAR(32) NOT NULL DEFAULT 'OFFLINE'`, `operationally_available BOOLEAN NOT NULL DEFAULT TRUE`, `last_seen_at TIMESTAMPTZ`, and `updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()` to `riders`.
   - Enforce `CHECK (assigned_order_count >= 0)`, `CHECK (assigned_order_count <= capacity)`, and `CHECK (availability_status IN ('AVAILABLE', 'BUSY', 'OFFLINE'))`, plus composite index `idx_riders_dispatch_pool`.
2. **Error Handling (`ErrorCode`, `ServiceUnavailableException`):**
   - Add `SERVICE_UNAVAILABLE` (`HttpStatus.SERVICE_UNAVAILABLE`, `503`) mapped cleanly via existing `GlobalExceptionHandler.handleTomatoException` whenever Redis is unreachable or throws `DataAccessException` during location ingestion or retrieval.
3. **Rider Module Extensions (`com.tomato.rider`):**
   - `RiderAvailabilityStatus` (`AVAILABLE`, `BUSY`, `OFFLINE`).
   - Location ingestion DTOs (`RiderLocationUpdateRequest`, `RiderLocationUpdateResponse`), operational availability DTO (`UpdateRiderAvailabilityRequest`), and internal read/eligibility models (`RiderLocationSnapshot`, `NearbyRiderCandidate`, `RiderEligibilityResult`).
   - Interfaces `RiderLocationQueryService` and `RiderDispatchEligibilityService` keeping Redis details encapsulated from future Phase 5 dispatch.
   - `RiderLocationController` (`POST /api/riders/{id}/location`) and extended `RiderController` (`PATCH /api/riders/me/availability`), plus `ADMIN`-only nearby/location inspection under `/api/admin/riders/**`.
4. **Redis 7 Integration & Infrastructure:**
   - Add `spring-boot-starter-data-redis` (`pom.xml`), `redis:7-alpine` with `redis-cli ping` healthcheck (`docker-compose.yml`), environment-driven `REDIS_HOST`/`REDIS_PORT`/`REDIS_PASSWORD` + `tomato.rider.location.*` properties (`application.yml`, `.env.example`), and a shared `redis:7-alpine` Testcontainer alongside PostgreSQL in `BasePostgresIT` (so `/actuator/health` and all Spring Boot ITs run against live Redis 7).

---

## 4. Proposed Redis Data Model & Atomicity

Configured via `tomato.rider.location.*` (`geo-key`, `last-seen-key`, `availability-key`):

| Key | Redis Type | Member / Field | Value / Score | Purpose |
|---|---|---|---|---|
| `tomato:riders:geo` | `GEO` (`ZSET`) | `<riderId>` | `(lng, lat)` geohash score | Sub-millisecond spatial indexing via `GEOADD` / `GEOSEARCH` |
| `tomato:riders:last_seen` | `ZSET` | `<riderId>` | Server `epochMillis` | O(log N) expiry sweeps via `ZRANGEBYSCORE` without `KEYS *` or TTL race bugs |
| `tomato:riders:availability` | `HASH` | `<riderId>` | `AVAILABLE \| BUSY \| OFFLINE` | Fast in-memory status filtering alongside heartbeat checks |

### Key Design Decisions
- **Zero Per-Ping PostgreSQL Writes on Steady-State Updates:** 5-second location pings read rider authorization/capacity and execute one atomic Redis Lua script (`upsert_rider_location`) updating `geo`, `last_seen`, and `availability` together. PostgreSQL `riders.availability_status` is updated only when state transitions (e.g., `OFFLINE -> AVAILABLE` or monitor eviction), avoiding database write amplification at 50,000 orders/day.
- **No Silent Fallback on Redis Outage:** If Redis is unreachable, `POST /api/riders/{id}/location` and location reads fail with `503 SERVICE_UNAVAILABLE` rather than returning stale database coordinates.
- **Web Mercator Coordinate Note:** DTO validation accepts valid WGS-84 coordinates (`lat` in `[-90, 90]`, `lng` in `[-180, 180]`). Because Redis `GEOADD` uses Web Mercator (`|lat| <= 85.05112878`), latitudes beyond Mercator bounds are handled explicitly rather than causing unhandled Redis syntax errors.

---

## 5. API Design

- **`POST /api/riders/{id}/location`** (`RIDER` own ID only, or `ADMIN`):
  - Request: `{ "lat": 19.8762, "lng": 75.3433, "accuracy": 8.5, "timestamp": "2026-12-24T12:00:00Z" }` (`accuracy` optional positive; `timestamp` optional telemetry ignored for online freshness).
  - Server receive time `Instant.now(clock)` is authoritative.
  - Rules enforced: inactive riders rejected (`403`); riders with `operationallyAvailable=false` or `assignedOrderCount >= capacity` never become `AVAILABLE` just from sending a ping (`status` reflects `OFFLINE` or `BUSY` and excludes them from `AVAILABLE` nearby candidates); active operationally available riders below capacity become `AVAILABLE`.
  - Response: `{ "success": true, "data": { "rider_id": "<UUID>", "status": "AVAILABLE", "location_updated": true, "last_seen": "<UTC>" }, "timestamp": "<UTC>" }`.
- **`PATCH /api/riders/me/availability`** (`RIDER` only): Explicitly toggles operational availability (`AVAILABLE`, `BUSY`, `OFFLINE`). Transitioning to `AVAILABLE` without a fresh Redis heartbeat keeps `status` as `OFFLINE` until a valid location ping arrives (Rule 1).
- **`GET /api/admin/riders/nearby` & `GET /api/admin/riders/{riderId}/location`** (`ADMIN` only): Safely exposes `RiderLocationQueryService` over HTTP for operational monitoring without exposing rider locations to customers, restaurants, or sibling riders.

---

## 6. Concurrency & Offline-Detection Strategy

1. **Atomic Ingestion & Eviction via Redis Lua Scripts:** Both location upsert (`GEOADD + ZADD + HSET`) and offline expiry sweeps (`ZRANGEBYSCORE + ZREM + HSET`) execute inside single-threaded Redis Lua scripts, eliminating partial-write inconsistencies where `GEO` exists without `last_seen` or vice versa, and preventing TTL expiry from stranding ghost members in `tomato:riders:geo`.
2. **Scheduled Offline Monitor (`RiderOfflineMonitor` / `RiderOfflineDetectionService`):**
   - Runs every `tomato.rider.location.offline-check-interval-ms` (`10000` ms default), querying `tomato:riders:last_seen` with cutoff `nowMs - (offlineThresholdSeconds * 1000)` using injectable `Clock`.
   - When `0` riders expire, performs `0` PostgreSQL queries. When expired riders are found, evicts them atomically from Redis GEO/last_seen (`OFFLINE` in `availability`) and runs one targeted `UPDATE ... WHERE id IN (...)` in PostgreSQL without clearing `operationally_available`.
3. **Two-Stage Nearby Search (`findNearbyAvailableRiders`):**
   - Stage 1 queries Redis `GEOSEARCH` (`BYRADIUS ... ASC WITHCOORD WITHDIST COUNT ...`), then batch-reads `last_seen` and `availability` to immediately discard stale (`now - lastSeen > maxAgeSeconds`) or non-`AVAILABLE` riders even between monitor sweeps.
   - Stage 2 batch-loads only the candidate UUIDs from PostgreSQL (`WHERE id IN (...)`) to confirm `active`, `user.active`, `operationallyAvailable`, and `assignedOrderCount < capacity`.

---

## 7. Test Strategy

- **Unit Tests:** Coordinate bounds, `NaN`/infinity checks, ownership & spoofing rejection, inactive rider & operational-unavailability rules, capacity bounds (`assignedOrderCount == capacity`), server-authoritative clock timestamps, and deterministic `MutableClock` offline threshold boundaries.
- **Testcontainers Integration Tests (PostgreSQL 16 + Redis 7):**
  - Flyway `V4` constraints (`assigned_order_count <= capacity`, enum check).
  - Real `GEOADD` / coordinate overwrites / `GEOSEARCH` radius filtering / capacity & operational exclusion.
  - Clock-controlled offline detection (`t0` online -> `t0 + 59s` online -> `t0 + 61s` marked `OFFLINE` and excluded -> resume ping becomes `AVAILABLE`; inactive rider never eligible).
  - Real Spring Data Redis failure (`503 SERVICE_UNAVAILABLE` with unreachable Redis port).
  - Role & ownership security tests (`RIDER` own vs spoof `403`, `CUSTOMER`/`RESTAURANT` `403`, unauthenticated `401`, `ADMIN` behavior).
- **Regression Suite:** Re-run full Phase 1–3 tests alongside all Phase 4 tests (`.\mvnw.cmd -B clean verify`) and verify live end-to-end flows with Docker Compose (`postgres` + `redis`).
