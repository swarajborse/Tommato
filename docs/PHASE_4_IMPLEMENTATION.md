# Phase 4 Implementation Report — Tomato Live Backend

## 1. Implemented Features & Modules

Extended `com.tomato` with Redis 7 GEO location ingestion, operational availability and capacity management, real-time nearby rider lookup, dispatch eligibility evaluation, and automated offline detection while preserving all Phase 1–3 behavior:

- **Database Migration (`src/main/resources/db/migration/V4__rider_management_extensions.sql`):**
  - Extended `riders` with `assigned_order_count` (default `0`), `availability_status` (`AVAILABLE | BUSY | OFFLINE`, default `OFFLINE`), `operationally_available` (default `TRUE`), `last_seen_at` (`TIMESTAMPTZ`), and `updated_at` (`TIMESTAMPTZ`).
  - Enforced `CHECK (assigned_order_count >= 0)`, `CHECK (assigned_order_count <= capacity)`, valid status enum `CHECK`, and composite index `idx_riders_dispatch_pool`.
- **Rider Domain, Configuration & Exceptions:**
  - `RiderAvailabilityStatus` (`AVAILABLE`, `BUSY`, `OFFLINE`), updated `Rider` entity and `RiderRepository` queries (`findWithUserById`, `findWithUserByUserId`, `findWithUserByIdIn`, `syncOnlineTransition`, `markRidersOfflineBatch`).
  - `RiderLocationProperties` bound to `tomato.rider.location.*` (`offline-threshold-seconds=60`, `max-age-seconds=60`, `search-radius-km=5`, `offline-check-interval-ms=10000`, `offline-monitor-enabled=true`, `geo-key`, `last-seen-key`, `availability-key`).
  - `ServiceUnavailableException` (`503 SERVICE_UNAVAILABLE`) + `ErrorCode.SERVICE_UNAVAILABLE`.
  - `SchedulingConfig` (`@EnableScheduling` toggleable via `tomato.rider.location.offline-monitor-enabled`).
  - `AdminService` synchronization when an admin activates/deactivates a `RIDER` user, keeping `riders.active`, `availability_status`, and Redis state consistent.
- **Redis 7 GEO & Heartbeat Store (`com.tomato.rider.redis.RedisRiderLocationStore`):**
  - Implements `RiderLocationStore` over `StringRedisTemplate` using atomic Lua scripts:
    - `upsertLocation`: `GEOADD` + `ZADD` (`epochMillis`) + `HSET` (`status`) in a single atomic Redis transaction (with Web Mercator clamping to `[-85.05112878, +85.05112878]` for polar boundary coordinates).
    - `sweepExpiredRiders`: `ZRANGEBYSCORE` (`-inf` to `cutoffInclusive`) removing stale members from `last_seen` and `geo` while setting `availability = OFFLINE`.
    - `markOfflineAndEvict`: `ZREM` on `last_seen` & `geo`, setting `availability = OFFLINE`.
  - `findNearby`: Redis 7 `GEOSEARCH` (`BYRADIUS ... ASC WITHCOORD WITHDIST COUNT ...`), paired with pipelined `ZSCORE` and `HMGET` batch reads.
  - Translates all Redis `DataAccessException` failures into `503 SERVICE_UNAVAILABLE` with zero silent fallback to PostgreSQL.
- **Location Ingestion, Query, Eligibility & Offline Detection Services:**
  - `RiderLocationService`: validates finite coordinate/accuracy bounds, enforces `RIDER` ownership (`403` against ID spoofing/inactive accounts) or explicit `ADMIN` permission, captures authoritative UTC server `Clock` timestamp, updates Redis atomically without writing steady-state 5-second pings to PostgreSQL, and preserves `BUSY`/`OFFLINE` states for unavailable/full-capacity riders.
  - `RiderLocationQueryService` / `RedisRiderLocationQueryService`: clean query boundary supporting latest coordinates, online status checks, and two-stage nearby search (Redis GEO + Redis freshness/status + targeted indexed PostgreSQL eligibility confirmation).
  - `RiderDispatchEligibilityService` / `DefaultRiderDispatchEligibilityService`: verifies active user & rider, operational availability, remaining capacity (`assignedOrderCount < capacity`), fresh heartbeat, and `AVAILABLE` status.
  - `RiderOfflineDetectionService` & `RiderOfflineMonitor`: scheduled background sweep evicting stale riders from Redis GEO/heartbeat indexes and transitioning corresponding PostgreSQL rows to `OFFLINE` without losing `operationally_available`.
- **HTTP Endpoints & Infrastructure:**
  - `POST /api/riders/{id}/location` (`RiderLocationController` — `RIDER` own ID or `ADMIN`)
  - `PATCH /api/riders/me/availability` (`RiderController` — `RIDER` only)
  - `GET /api/admin/riders/nearby`, `GET /api/admin/riders/{riderId}/location`, `GET /api/admin/riders/{riderId}/eligibility` (`AdminRiderController` — `ADMIN` only)
  - Added `redis:7-alpine` with `redis-cli ping` healthcheck in `docker-compose.yml`, environment placeholders in `.env.example`, OpenAPI updates (`v4 (Phase 4)`), and `redis:7-alpine` + `postgres:16-alpine` Testcontainers setup in `BasePostgresIT`.

---

## 2. Automated Test Suite Results (`.\mvnw.cmd -B clean verify`)

- **Surefire Unit Tests:** **55 / 55 passed** (`0` failures, `0` errors, `0` skipped)
  - Phase 4 suites: `RiderAvailabilityAndEligibilityUnitTest` (4), `RiderLocationServiceTest` (4), `RiderOfflineDetectionServiceTest` (2), `StartupSecretsValidatorTest` (4)
  - Phase 1–3 regression suites: `AdminBootstrapServiceTest` (4), `ApiResponseTest` (2), `ValidatorsTest` (2), `OrderPricingServiceTest` (2), `OrderRequestHashServiceTest` (2), `OrderServiceIdempotencyUnitTest` (3), `OrderStateMachineTest` (2), `OrderStatusServicePaymentEligibilityTest` (3), `WebhookSignatureServiceTest` (7), `MockPaymentProviderTest` (1), `PaymentServiceUnitTest` (4), `AuthServiceTest` (5), `JwtServiceTest` (4)
- **Failsafe Integration Tests (PostgreSQL 16 + Redis 7 Testcontainers):** **46 / 46 passed** (`0` failures, `0` errors, `0` skipped)
  - Phase 4 suites:
    - `RiderDatabaseFoundationIT` (2): `V4` migration, `OFFLINE` / zero-assigned defaults, `assigned_order_count <= capacity` and enum constraints
    - `RedisRiderLocationIntegrationIT` (1): `GEOADD` inserts & updates, Redis `GEOPOS` verification, `GEOSEARCH` radius filtering, `BUSY`/full-capacity exclusion, `AdminRiderController` nearby inspection, dispatch eligibility checks
    - `RiderOfflineDetectionIT` (2): controllable `Clock` proving online at `T0`, still online at `T0+59s`, `OFFLINE` + Redis eviction at `T0+61s`, idempotent repeated sweeps, recovery on resumed ping at `T0+70s`, operational/inactive protections, and preservation of `assignedOrderCount` across pings
    - `RiderRedisFailureIT` (1): unreachable Redis port returning `503 SERVICE_UNAVAILABLE` on both location ingestion and nearby search
    - `RiderSecurityAndValidationIT` (2): own vs spoofed rider `403`, customer/restaurant `403`, unauthenticated `401`, admin location ingestion `200`, coordinate/accuracy `400` bounds, polar latitude clamping (`90.0, 180.0`), and 10-rider `capacity=2` challenge scenario
  - Phase 1–3 regression suites: `OpenApiAndSwaggerIT` (2), `ValidationAndErrorHandlingIT` (2), `FlywayFoundationIT` (6), `JpaPersistenceIT` (2), `OrderDatabaseFoundationIT` (2), `PaymentDatabaseFoundationIT` (2), `OrderAuthorizationIT` (1), `OrderCreationAndIdempotencyIT` (4), `OrderStateMachineAndPaymentIT` (4), `PaymentOrderIntegrationIT` (2), `PaymentWebhookIdempotencyAndConcurrencyIT` (3), `PaymentWebhookSecurityIT` (2), `AuthenticationIT` (3), `RoleAuthorizationIT` (3)

---

## 3. Live End-to-End Verification (`docker compose up -d --wait postgres redis`)

Executed packaged `tomato-live-0.1.0-SNAPSHOT.jar` against containerized PostgreSQL 16 (port `5433`) and Redis 7 (port `16379`):
- Flyway migrated cleanly through `V4__rider_management_extensions.sql` (`now at version v4`); `/actuator/health` reported `200 UP` (including Redis health).
- Verified newly registered rider started `OFFLINE` with `capacity=2`, `assignedOrderCount=0`.
- Confirmed `401` unauthenticated, `403` customer access, and `403` cross-rider ID spoofing rejections.
- Verified `POST /api/riders/{id}/location` (`200`, `status=AVAILABLE`), coordinate overwrite verified via `docker exec tomato-live-redis redis-cli GEOPOS tomato:riders:geo`, and `HGET tomato:riders:availability` = `AVAILABLE`.
- Verified `PATCH /api/riders/me/availability` (`BUSY`) kept Rider 2 `BUSY` upon subsequent pings and excluded Rider 2 from `/api/admin/riders/nearby`.
- With `RIDER_OFFLINE_THRESHOLD_SECONDS=4` and `RIDER_OFFLINE_CHECK_INTERVAL_MS=2000`, observed `RiderOfflineMonitor` automatically evicting stale Rider 1 (`Offline detection sweep evicted 1 expired riders from Redis and transitioned 1 PG rows to OFFLINE`), returning `0` nearby riders and `pgStatus=OFFLINE`.
- Confirmed `/v3/api-docs` and `/swagger-ui/index.html` returned `200`, zero secrets leaked in logs, and clean container teardown (`docker compose down -v`).

---

## 4. Known Limitations & Phase 5 Handoff

- **No Automatic Assignment / Offer Workflow Yet:** Riders do not receive or accept dispatch offers, and `assigned_order_count` increments / `READY -> PICKED_UP -> DELIVERED` transitions remain deferred to Phase 5.
- **No WebSockets or Outbox Streaming:** Real-time push notifications to rider/customer clients and Kafka eventing remain deferred to later phases.
- **Static Radius Fetch Multiplier:** `RedisRiderLocationQueryService` requests `max(limit * 3, 50)` GEO candidates before capacity/status post-filtering; future dense urban zones can tune this multiplier or maintain a secondary `available_only` GEO index if needed.
