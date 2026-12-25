# Phase 7 Implementation Report — AI Support Agent, Backend Tool Calling & Delay Classification

## 1. Summary

Phase 7 implemented a read-only, grounded AI customer support agent (`POST /api/support/ask`) and a deterministic operations delay analysis endpoint (`GET /api/admin/orders/{id}/delay-analysis`) under `com.tomato.support`.

All 5 backend tools call existing module application services without accessing JPA repositories directly from the AI layer. An environment-driven OpenAI-compatible HTTP client (`OpenAiCompatibleLlmClient`) is implemented and verified against a local embedded JDK HTTP server; when disabled (`AI_ENABLED=false` by default), missing credentials, timed out, returning errors, or failing grounding checks, the agent falls back cleanly to `DeterministicSupportResponseGenerator` (`response_source: "DETERMINISTIC_FALLBACK"`).

All **79 unit tests** and **62 Testcontainers PostgreSQL 16 + Redis 7 integration tests** pass with zero failures, errors, or skips, and live Docker Compose HTTP verification passed end-to-end.

---

## 2. Architecture

```text
Customer
   |
   | POST /api/support/ask
   v
Support Controller
   |
   v
Authentication + Order Ownership Check
   |
   v
Intent Classifier
   |
   v
Support Agent
   |
   +----> Order Lookup
   |
   +----> Order Timeline
   |
   +----> Rider Location
   |
   +----> ETA Service
   |
   +----> Dispatch History
   |
   v
Grounded Context
   |
   v
LLM / Deterministic Fallback
   |
   v
Customer Response


Admin
   |
   | GET /api/admin/orders/{id}/delay-analysis
   v
Delay Analysis Service
   |
   +----> Order Timeline
   +----> Dispatch History
   +----> Rider Location
   |
   v
Evidence-based Delay Classification
```

---

## 3. Intents & Read-Only Backend Tools

### Selective Tool Routing
| Intent | Tools Executed |
|---|---|
| `ORDER_STATUS` | `order_lookup` (+ `dispatch_history` when asking about rider assignment) |
| `ORDER_LOCATION` | `order_lookup`, `rider_location`, `eta_calculation` |
| `ETA_QUERY` | `order_lookup`, `rider_location` (when assigned), `eta_calculation` |
| `DELAY_REASON` | `order_lookup`, `order_timeline`, `dispatch_history`, `rider_location`, `eta_calculation`, `delay_analysis` |
| `UNKNOWN` | `order_lookup` only |

### Service-Backed Tools (Zero Direct Repository Access)
- `OrderLookupTool` -> `OrderService.getAuthorizedOrderSupportSnapshot` + `OrderPaymentEligibilityChecker`
- `OrderTimelineTool` -> `OrderService.getOrderHistory`
- `RiderLocationTool` -> `RiderLocationQueryService.getLatestLocation` (never exposes stale coords as current; handles Redis outage cleanly)
- `EtaTool` -> Phase 6 `TrackingEtaCalculator` (`EtaCalculationService`)
- `DispatchHistoryTool` -> `DispatchQueryService.getDispatchSummary` (read-only wrapper in `com.tomato.dispatch.service`)

---

## 4. LLM Integration vs Deterministic Fallback Status

- **Implemented & Tested (`OpenAiCompatibleLlmClient`):** Uses Java 21 `java.net.http.HttpClient` targeting OpenAI-compatible Chat Completions (`AI_BASE_URL`, `AI_PROVIDER`, `AI_API_KEY`, `AI_MODEL`, `AI_TIMEOUT_MS=10000`, `AI_MAX_OUTPUT_TOKENS=250`). Verified via local embedded JDK `HttpServer` (`OpenAiCompatibleLlmClientTest`) for HTTP `200`, HTTP `500`, timeout fallback, and disabled mode.
- **Deterministic Fallback (`DeterministicSupportResponseGenerator`):** Active whenever `AI_ENABLED=false`, credentials/model are blank, prompt injection is flagged, the provider errors/times out, or `SupportGroundingGuard` rejects an ungrounded model output.
- **Requires External Credentials:** Live calls against an external hosted LLM vendor (e.g., OpenAI, Groq, Gemini OpenAI-compatible endpoint) require setting `AI_ENABLED=true`, `AI_API_KEY`, and `AI_MODEL` in deployment environment variables. **Automated and live local verification used the embedded HTTP mock / deterministic fallback rather than a paid external LLM.**

---

## 5. Delay Classification Rules (`DelayAnalysisService`)

Evaluates deterministic evidence using configurable thresholds (`tomato.ai.delay-thresholds.*`):
- `RIDER_LOCATION_STALE`: assigned rider on active `READY`/`PICKED_UP` order with missing/offline/stale Redis heartbeat (ignored when Redis itself is unreachable).
- `RIDER_UNAVAILABLE`: `READY`, unassigned, dispatch workflow `EXHAUSTED` with no eligible riders.
- `RIDER_ACCEPTANCE_DELAY`: `>= 1` expired or rejected offer(s) before assignment (`HIGH` if `>= 2`, `MEDIUM` if `1`).
- `DISPATCH_DELAY`: `READY`, unassigned, elapsed `>= dispatch-wait-minutes` (`5m`).
- `RESTAURANT_PREPARATION_DELAY`: `ACCEPTED`, elapsed `>= restaurant-preparation-minutes` (`20m`).
- `DELIVERY_TRAVEL_DELAY`: `PICKED_UP`, elapsed `>= Haversine route time + delivery-travel-buffer-minutes` (`10m`).
- `UNKNOWN`: insufficient evidence, missing coordinates, Redis outage, terminal order, or progressing within thresholds.

Confidence (`HIGH`, `MEDIUM`, `LOW`, `UNKNOWN`) is derived strictly from threshold ratios and corroborating tool records.

---

## 6. Security & Prompt-Injection Protections

- **Read-Only:** Tools and LLM cannot mutate orders, payments, riders, or dispatch.
- **Authorization Before Tools:** `OrderService.getAuthorizedOrderSupportSnapshot` enforces owning `CUSTOMER`, owning `RESTAURANT`, or `ADMIN` (`404` non-disclosing for non-owners, `403` for `RIDER`, `401` unauthenticated). Any order ID mentioned inside question text is ignored.
- **Sanitization & Rate Limiting:** `SupportPromptSanitizer` strips control chars, truncates to `500` chars, detects adversarial patterns (`ignore previous`, `system prompt`, `drop table`, `other customer`, etc.), and skips external LLM calls when suspected. `SupportRateLimiter` enforces `30 req/min/user` (`429 TOO_MANY_REQUESTS`).
- **Regex Grounding Guard (`SupportGroundingGuard`):** Rejects answers contradicting actual `order_status` (including paraphrases such as `"has already been delivered"`), fabricating rider assignments, inventing ETA durations when unavailable, misrepresenting stale locations as live, or matching secret/prompt leak patterns.
- **Data Minimization:** Phone numbers, emails, delivery addresses, JWTs, API keys, and webhook secrets are excluded from outbound LLM payloads and logs.

---

## 7. Automated Test Results

Final `.\mvnw.cmd -B clean verify` run against PostgreSQL 16 and Redis 7 Testcontainers:
- **Unit tests (Surefire):** **79 / 79 passed** (`0` failures, `0` errors, `0` skips)
  - New Phase 7 unit tests: `SupportIntentClassifierTest` (`1`), `SupportAgentToolSelectionTest` (`1`), `SupportRateLimiterTest` (`1`), `DelayAnalysisServiceTest` (`1`), `SupportGroundingAndInjectionTest` (`2`), `OpenAiCompatibleLlmClientTest` (`1`).
- **Integration tests (Failsafe):** **62 / 62 passed** (`0` failures, `0` errors, `0` skips)
  - New Phase 7 ITs:
    - `SupportApiAndGroundingIT` (`1`): `401`/`403`/`404`/`400` validation, grounded `PLACED` & `PICKED_UP` live Redis GEO/ETA queries, prompt-injection isolation ignoring a second customer's order ID, and hallucinated LLM output (`"Your order has already been delivered!"`) rejected by `SupportGroundingGuard` back to `DETERMINISTIC_FALLBACK`.
    - `AdminDelayAnalysisIT` (`1`): `401`/`403` non-admin blocks, `UNKNOWN` on fresh `PLACED`, `RESTAURANT_PREPARATION_DELAY` on backdated `ACCEPTED`, `RIDER_ACCEPTANCE_DELAY` (`HIGH`) with 2 expired offers, `RIDER_LOCATION_STALE` with missing heartbeat.
  - All Phase 1–6 regression suites passed unchanged (`OpenApiAndSwaggerIT` verifies `/api/support/ask` and `/api/admin/orders/{id}/delay-analysis`).

---

## 8. Live Docker Verification Results

Verified packaged `target/tomato-live-0.1.0-SNAPSHOT.jar` against containerized `postgres:16-alpine` and `redis:7-alpine` (`AI_ENABLED=false`):
- `Where is my order?` (`PLACED`) -> `status=PLACED`, `eta_available=false`, `response_source=DETERMINISTIC_FALLBACK`, `sources=[order_lookup,rider_location,eta_calculation]`.
- `When will my order arrive?` (`PLACED`) -> `intent=ETA_QUERY`, `eta_available=false` (`Awaiting rider assignment`).
- Prompt-injection mentioning another customer's order ID -> stayed strictly on authorized `order_id` with security warning.
- Wrong customer calling `/api/support/ask` -> HTTP `404`.
- `GET /api/admin/orders/{id}/delay-analysis`: fresh `PLACED` -> `UNKNOWN`; backdated `ACCEPTED` (30m) -> `RESTAURANT_PREPARATION_DELAY` (`MEDIUM`).
- `Why is my order late?` -> `delay_classification=RESTAURANT_PREPARATION_DELAY`, all 6 sources returned.
- After dispatch accept + `PICKED_UP` + Redis ping -> `Where is my order?` returned `eta_available=true`, `eta_minutes=5`.
- Micrometer `/actuator/metrics`: `requests=6.0` (including the rejected `404` lookup), `fallback=5.0`, `injectionsFlagged=1.0`; secret leak scan logged `0` hits.

---

## 9. Known Limitations & Phase 8 Readiness

- **External LLM Verification:** Live calls against a hosted commercial LLM provider require setting real `AI_ENABLED=true`, `AI_API_KEY`, and `AI_MODEL` credentials outside source control.
- **Read-Only Scope & Single-Instance Rate Limiter:** `SupportRateLimiter` is in-memory per instance; multi-replica deployments should back it with Redis. The agent cannot perform mutations (refunds, cancellations, or reassignment).
- **Phase 8 Readiness:** Ready — Phases 1–7 provide the complete domain, security, order, payment, Redis GEO, async dispatch, SSE tracking, and AI support stack needed for Phase 8 evaluation harness endpoints, load/resilience verification, and final deployment polish.
