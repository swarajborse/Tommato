# Tomato Live — Interview Walkthrough Guide (`docs/INTERVIEW_PREPARATION.md`)

20 concise, source-accurate answers grounded directly in the Tomato Live codebase.

---

### 1. Explain the overall architecture.
- **Simple:** Clients hit a Spring Boot REST API backed by PostgreSQL (durable orders, payments, dispatch state), Redis 7 (live rider GPS & heartbeats), an async dispatch worker, SSE tracking, and a read-only AI support assistant.
- **Why:** Separates high-frequency ephemeral GPS data from ACID order/financial data and keeps slow dispatch work off HTTP threads.
- **Refs:** `TomatoApplication.java`, `docs/ARCHITECTURE.md`, `V1`–`V5`.
- **Interview answer:** *"Tomato Live is a package-by-feature Java 21 / Spring Boot 3.5.7 modular monolith: orders, payments, and dispatch state live in PostgreSQL 16 via Flyway, 5-second rider coordinates live in Redis 7 GEO via Lua, `READY` transitions enqueue a transactional outbox processed asynchronously, and customers receive live SSE updates with Haversine ETAs."*

### 2. Why did you choose a modular monolith?
- **Simple:** One deployable app organized by domain package (`order`, `payment`, `rider`, `dispatch`, `tracking`, `support`, `eval`) communicating through clean Java interfaces.
- **Why:** Avoids distributed-transaction complexity, network hops, and microservice ops overhead for a 50k orders/day single-city target while keeping future extraction seams (`OrderPaymentEligibilityChecker`, `OrderDispatchHook`, `TrackingRouter`).
- **Refs:** `src/main/java/com/tomato/*`, `docs/ARCHITECTURE.md`.
- **Interview answer:** *"At ~0.58 avg orders/sec, ACID PostgreSQL transactions across orders, dispatch, and capacity give stronger correctness guarantees than distributed sagas. Strict module interfaces keep extraction cheap later."*

### 3. How do you prevent double assignment?
- **Simple:** Every dispatch and acceptance acquires row locks in the same order and PostgreSQL enforces partial unique indexes so two `PENDING` or `ACCEPTED` offers cannot coexist for one order.
- **Why:** In-memory Java `synchronized` fails across multiple instances; database locks and unique constraints are the final arbiter.
- **Refs:** `RiderOfferService.java:225-269`, `DispatchWorkerService.java:235`, `V5__dispatch_engine.sql:27,59,63`.
- **Interview answer:** *"We combine a global pessimistic lock order (`orders -> dispatch_workflows -> dispatch_offers -> riders`) with PostgreSQL partial unique indexes limiting one `PENDING` and one `ACCEPTED` offer per order. Proven by `DispatchConcurrencyIT` and zero duplicate assignments across 300 simulated orders."*

### 4. How do you enforce rider capacity?
- **Simple:** Lock the rider row in PostgreSQL, verify `assigned_order_count < capacity`, increment atomically, and guard decrement on delivery with `capacity_released`.
- **Why:** Redis discovers candidates fast, but only PostgreSQL enforces exact slot counts under racing orders.
- **Refs:** `RiderOfferService.java:266-274`, `DefaultOrderDispatchHook.java:62-67`, `V4__rider_management_extensions.sql:10-11`.
- **Interview answer:** *"PostgreSQL is the source of truth with `CHECK (assigned_order_count <= capacity)` plus `SELECT ... FOR UPDATE` on the rider row during acceptance. On `DELIVERED` or post-assignment `CANCELLED`, `orders.capacity_released` guarantees exactly-once slot release."*

### 5. What happens when a rider accepts after 30 seconds?
- **Simple:** Acceptance checks server UTC time against `expires_at` right inside the locked transaction and rejects with HTTP `409 OFFER_EXPIRED`.
- **Why:** Background expiration sweeps run every 2 seconds, so a rider could race in between `expires_at` and the sweep.
- **Refs:** `RiderOfferService.java:240,325`, `DispatchExpirationService.java`.
- **Interview answer:** *"We never trust only the background sweeper. `validatePendingNotExpired` checks `!now.isBefore(offer.getExpiresAt())` under row lock, rejecting late accepts with `409 OFFER_EXPIRED` while `DispatchExpirationService` cascades to the next nearest eligible rider."*

### 6. How does Redis GEO find nearby riders?
- **Simple:** Calls Redis 7 `GEOSEARCH` centered on restaurant `(lng, lat)` sorted ascending by distance, then checks heartbeat freshness and PostgreSQL durability flags.
- **Why:** Avoids scanning all PostgreSQL `riders` rows with trigonometry on every order.
- **Refs:** `RedisRiderLocationStore.java`, `RedisRiderLocationQueryService.java`.
- **Interview answer:** *"`RedisRiderLocationStore` queries `tomato:riders:geo` via `GEOSEARCH ... BYRADIUS ASC`, pairs pipelined `ZSCORE` (`last_seen`) and `HMGET` (`availability`), then confirms active/capacity state against indexed PostgreSQL rows."*

### 7. How do you handle rider location updates every 5 seconds?
- **Simple:** One short read-only DB auth check, one atomic Redis Lua script (`GEOADD` + `ZADD` + `HSET`), and zero PostgreSQL write unless availability status changes.
- **Why:** 100 riders x 12 pings/min = 1.728M updates/day; writing every ping to PostgreSQL wastes WAL/IOPS.
- **Refs:** `RiderLocationService.java:53-74`, `RedisRiderLocationStore.java:41-44,85`.
- **Interview answer:** *"Steady-state pings never hit PostgreSQL for writes — we validate ownership in a rollback-only read TX, close the DB connection, and run one Lua script updating GEO, heartbeat ZSET, and status hash atomically. Outages return `503` instead of stale PG fallback."*

### 8. Why use a transactional outbox?
- **Simple:** The `READY` status update and dispatch job row commit together in PostgreSQL so crashes can't lose dispatch events.
- **Why:** Publishing to an async executor or broker directly before/after commit risks phantom events on rollback or dropped events on crash.
- **Refs:** `DispatchWorkflowService.java:65,96-103`, `DispatchOutboxListener.java`, `V5__dispatch_engine.sql:86`.
- **Interview answer:** *"`OrderStatusService` persists `READY` and `dispatch_outbox_events` (`ORDER_READY:{orderId}`) in one ACID transaction. An `AFTER_COMMIT` `@Async` listener handles the fast path, while a scheduled poller guarantees at-least-once recovery."*

### 9. Why use `FOR UPDATE SKIP LOCKED`?
- **Simple:** Lets multiple worker threads/instances claim different pending outbox rows simultaneously without blocking on each other.
- **Why:** Prevents head-of-line locking and duplicate processing when scaling dispatch workers horizontally.
- **Refs:** `DispatchOutboxEventRepository.java`, `DispatchWorkerService.java:171`.
- **Interview answer:** *"`claimByIdForUpdateSkipLocked` skips rows currently leased by another worker so parallel workers process distinct orders cleanly while expired `PROCESSING` leases remain reclaimable after a crash."*

### 10. How does payment webhook idempotency work?
- **Simple:** Store every event ID and SHA-256 hash of its raw body uniquely in PostgreSQL (`payment_webhook_events`). Same ID + same hash -> `200 duplicate:true`; same ID + different hash -> `409`.
- **Why:** Payment providers retry at-least-once; double-charging or mutating `paid_at` must be impossible even under concurrent retries.
- **Refs:** `PaymentWebhookService.java`, `WebhookProcessingTxService.java`, `V3__payment_management.sql`.
- **Interview answer:** *"We combine a `UNIQUE (provider_event_id)` row claimed in `REQUIRES_NEW` with SHA-256 raw payload hashing and a partial unique index `uq_payments_order_succeeded`. Legitimate retries return `200 duplicate:true` with zero mutation; conflicting payloads return `409`."*

### 11. How does HMAC signature verification work?
- **Simple:** Read raw HTTP request bytes before JSON parsing, compute `HMAC-SHA256(secret, "<t>.<rawBody>")`, verify timestamp freshness (`±300s`), and compare digests in constant time.
- **Why:** Re-serializing JSON alters whitespace/field order; `MessageDigest.isEqual` blocks timing side-channels; timestamp checks block old replays.
- **Refs:** `PaymentWebhookController.java`, `WebhookSignatureService.java`.
- **Interview answer:** *"Before touching Jackson or the DB, `WebhookSignatureService` parses `X-Signature: t=...,v1=...`, enforces `±300s` freshness, recomputes `HmacSHA256` over raw bytes, and compares with `MessageDigest.isEqual`."*

### 12. How does SSE tracking work?
- **Simple:** Authenticated clients open `GET /api/orders/{id}/track`, receive a committed initial snapshot, and then live after-commit events (`order_status`, `rider_assigned`, `rider_location`, `eta_update`, `order_delivered`, `heartbeat`).
- **Why:** Order tracking is primarily server-to-client over standard HTTP/1.1 or HTTP/2 without WebSocket handshake overhead.
- **Refs:** `OrderTrackingController.java`, `OrderTrackingService.java`, `InMemoryTrackingRouter.java`, `TrackingDomainEventListener.java`.
- **Interview answer:** *"We use Spring MVC `SseEmitter` backed by `AFTER_COMMIT` `@Async` listeners so rolled-back writes never leak. Pre-stream auth returns JSON errors, `Last-Event-ID` recovers from the latest snapshot, and Phase 9 bounded sequence/dedup caches."*

### 13. How is ETA calculated?
- **Simple:** Stage-aware Haversine distance divided by configurable average speed (`25 km/h`, floor `5 km/h`), plus a `3 min` restaurant pickup buffer before `PICKED_UP`.
- **Why:** Deterministic, explainable, zero external maps dependency or invented precision.
- **Refs:** `EtaCalculationService.java`.
- **Interview answer:** *"Before pickup we compute `rider -> restaurant -> delivery` plus a 3-minute buffer; after pickup we compute `rider -> delivery` directly. Unassigned orders or stale/offline riders return `available: false` explicitly rather than guessing."*

### 14. How does the AI support agent access real order data?
- **Simple:** Intent routing picks only the relevant read-only Java tools (`OrderLookup`, `OrderTimeline`, `RiderLocation`, `EtaTool`, `DispatchHistory`, `DelayAnalysis`), each calling existing module services after ownership verification.
- **Why:** Prevents hallucinations, SQL injection, and unauthorized cross-customer data leaks.
- **Refs:** `SupportAgent.java`, `SupportIntentClassifier.java`, `src/main/java/com/tomato/support/tool/*`.
- **Interview answer:** *"The agent has zero direct JPA repository access. It authorizes ownership first, selects only needed service-backed tools, sends minimized PII-free facts to `OpenAiCompatibleLlmClient`, and validates answers with regex `SupportGroundingGuard`."*

### 15. What happens if the external LLM fails?
- **Simple:** Timeouts, HTTP errors, disabled config (`AI_ENABLED=false`), prompt-injection flags, or grounding-guard rejections seamlessly return `DeterministicSupportResponseGenerator` (`response_source: "DETERMINISTIC_FALLBACK"`).
- **Why:** Core customer support stays fast and accurate even when a third-party LLM is slow, down, or hallucinating.
- **Refs:** `SupportAgent.java`, `OpenAiCompatibleLlmClient.java`, `SupportGroundingGuard.java`, `DeterministicSupportResponseGenerator.java`.
- **Interview answer:** *"The LLM is strictly an optional phrasing layer. Any failure, timeout, injection flag, or contradiction caught by regex `SupportGroundingGuard` drops cleanly to grounded deterministic templates."*

### 16. What are the current single-instance limitations?
- **Simple:** `InMemoryTrackingRouter` (SSE fan-out) and `SupportRateLimiter` live inside one JVM's memory.
- **Why:** Keeps single-instance dev/eval setup simple without prematurely adding broker infrastructure.
- **Refs:** `InMemoryTrackingRouter.java`, `SupportRateLimiter.java`.
- **Interview answer:** *"Two components are single-JVM: SSE subscriber routing and the `/api/support/ask` rate limiter. Both sit behind clean abstractions ready to swap to Redis Pub/Sub and Redis counters."*

### 17. What would you change to support multiple application instances?
- **Simple:** Replace `InMemoryTrackingRouter` with Redis Pub/Sub, back `SupportRateLimiter` with Redis atomic counters/Lua, put shared rate limits at the API gateway, and sort fallback rider lock IDs (`F-05`).
- **Why:** PostgreSQL locking, outbox `SKIP LOCKED`, Redis GEO, and JWT auth are **already** multi-instance safe!
- **Refs:** `TrackingRouter.java`, `SupportRateLimiter.java`, `DispatchWorkerService.java:276`.
- **Interview answer:** *"Core dispatch, payments, idempotency, and Redis GEO already scale horizontally. We'd only need Redis Pub/Sub for cross-instance SSE fan-out, Redis-backed rate limits, and a shared TLS/sticky-optional ingress."*

### 18. What are the bottlenecks at 50,000 orders/day?
- **Simple:** Peak evening bursts (5–10x the `0.58 orders/sec` average), HikariCP pool size (`20`), single-threaded fallback scheduler pollers, and SSE connection memory/file descriptors.
- **Why:** Averages mislead; 10–20 orders/sec dinner peaks plus polling riders stress DB connections before CPU.
- **Refs:** `application.yml`, `AsyncConfig.java`, `DispatchWorkerScheduler.java`.
- **Interview answer:** *"50k/day is easy on average, so dinner peaks matter: HikariCP `max=20`, `GET /api/riders/{id}/offers` polling load (`6,600` calls in our 300-order sim!), and SSE sockets. Moving rider offers to push notifications and sizing pools/read replicas solves it."*

### 19. How would you improve dispatch latency?
- **Simple:** Lower `outbox-poll-interval-ms`, push offers over SSE/FCM instead of 1s rider polling, pre-warm a `GEO` index of `AVAILABLE` riders only, and optionally batch/parallelize dispatch workers.
- **Why:** Our 300-order sim showed `READY` HTTP p50 `263 ms`, `READY -> first offer` p50 `2.07 s` (dominated by 1s simulator poll interval + async processing).
- **Refs:** `DispatchWorkerService.java`, `RiderOfferController.java`, `reports/sim_report_20261226_112340.md`.
- **Interview answer:** *"First eliminate client polling by pushing new offers over SSE/WebSocket/FCM, then tune `dispatchTaskExecutor` and `outbox` batching, and maintain an `available-only` Redis GEO index in dense zones."*

### 20. How would you scale location writes?
- **Simple:** Redis Cluster sharded by city/geohash cell, pipelined/batched ingestion at the edge, and adaptive ping intervals (faster when `PICKED_UP`, slower when idle `AVAILABLE`).
- **Why:** Single-node Redis easily handles 100–5,000 riders; city-wide fleets (50k+ riders) eventually hit single-thread CPU/network limits.
- **Refs:** `RedisRiderLocationStore.java`, `RiderLocationService.java`.
- **Interview answer:** *"Today one Redis 7 instance handles 27+ pings/s at `0.36% CPU` and `8.5 MiB RAM`. To scale 100x, shard GEO keys by city/region across Redis Cluster, use adaptive client ping intervals, and stream historical trails asynchronously to object/time-series storage."*
