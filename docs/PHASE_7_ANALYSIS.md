# Phase 7 Analysis — AI Support Agent, Backend Tool Calling & Delay Classification

## 1. Baseline Repository Inspection

Baseline at commit `bd9ad32` (`main`, post-Phase 6):
- **Unit tests (Surefire):** **72 / 72 passed** (`0` failures, `0` errors, `0` skips)
- **Integration tests (Failsafe with PostgreSQL 16 + Redis 7 Testcontainers):** **60 / 60 passed** (`0` failures, `0` errors, `0` skips)
- **Existing AI / LLM integrations:** None present in `pom.xml` or source tree. All configuration remains environment-driven without adding heavy third-party SDKs.

### Existing Backend Services Reused as Read-Only Tools
- `OrderService.getOrderById(orderId, principal)` + `OrderPaymentEligibilityChecker.checkAcceptanceEligibility(orderId)` + new read-only `OrderService.getOrderTrackingState(orderId, principal)` -> **`OrderLookupTool`**
- `OrderService.getOrderHistory(orderId, principal)` -> **`OrderTimelineTool`**
- `RiderLocationQueryService.getLatestLocation(riderId)` (Phase 4 Redis GEO + heartbeat freshness) -> **`RiderLocationTool`**
- `TrackingEtaCalculator.calculateEta(orderState, riderLocation, now)` (Phase 6 Haversine `EtaCalculationService`) -> **`EtaTool`**
- New read-only `DispatchQueryService.getDispatchSummary(orderId)` (thin wrapper in `com.tomato.dispatch.service`) -> **`DispatchHistoryTool`**

No class in `com.tomato.support` accesses JPA repositories directly; all reads go through owning module services after authorization.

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

## 3. Supported Intents & Selective Tool Routing

| Intent | Example Question | Tools Executed |
|---|---|---|
| `ORDER_STATUS` | "What is my order status?" | `OrderLookup` (+ `DispatchHistory` if question asks about rider assignment) |
| `ORDER_LOCATION` | "Where is my order?" | `OrderLookup`, `RiderLocation`, `EtaTool` |
| `ETA_QUERY` | "When will my order arrive?" | `OrderLookup`, `EtaTool` (uses `RiderLocation` internally if assigned) |
| `DELAY_REASON` | "Why is my order late?" | `OrderLookup`, `OrderTimeline`, `DispatchHistory`, `RiderLocation`, `EtaTool`, `DelayAnalysis` |
| `UNKNOWN` | Ambiguous or unrelated request | `OrderLookup` only (safe grounded status reply) |

---

## 4. Delay Classification Methodology (`DelayAnalysisService`)

Deterministic rule-based analysis using configurable thresholds (`tomato.ai.delay-thresholds.*`):
- `restaurant-preparation-minutes`: `20`
- `dispatch-wait-minutes`: `5`
- `delivery-travel-buffer-minutes`: `10`
- `rider-stale-seconds`: `60`

Classifications:
- `RIDER_LOCATION_STALE`: assigned rider on active `READY`/`PICKED_UP` order with missing/offline/stale Redis heartbeat (excluding Redis outage scenarios).
- `RIDER_UNAVAILABLE`: `READY`, unassigned, dispatch workflow `EXHAUSTED` or failure reason reports no eligible online riders.
- `RIDER_ACCEPTANCE_DELAY`: `>= 1` expired or rejected offer(s) recorded before assignment (`HIGH` confidence if `>= 2` and unassigned, `MEDIUM` otherwise).
- `DISPATCH_DELAY`: `READY`, unassigned, wait exceeds `dispatch-wait-minutes`.
- `RESTAURANT_PREPARATION_DELAY`: `ACCEPTED` (or completed `ACCEPTED -> READY` leg) exceeds `restaurant-preparation-minutes`.
- `DELIVERY_TRAVEL_DELAY`: `PICKED_UP`, elapsed travel exceeds Haversine expected travel time + `delivery-travel-buffer-minutes`.
- `UNKNOWN`: insufficient evidence, missing coordinates, terminal order without SLA breach evidence, or Redis unreachable.

Confidence levels (`HIGH`, `MEDIUM`, `LOW`, `UNKNOWN`) are computed deterministically from threshold ratios and corroborating tool records—never guessed by an LLM.

---

## 5. LLM Provider & Fallback Strategy

- Provider client (`OpenAiCompatibleLlmClient`) uses Java 21 `java.net.http.HttpClient` targeting any OpenAI-compatible Chat Completions endpoint (`AI_BASE_URL`, `AI_PROVIDER`, `AI_API_KEY`, `AI_MODEL`, `AI_TIMEOUT_MS`, `AI_MAX_OUTPUT_TOKENS`).
- Disabled by default (`tomato.ai.enabled=false`). When disabled, missing credentials, timed out, returning non-2xx, or producing ungrounded/unsafe output, `SupportAgent` falls back cleanly to `DeterministicSupportResponseGenerator` and marks `response_source = "DETERMINISTIC_FALLBACK"`.
- Zero external paid LLM calls are required for automated testing (verified via local embedded HTTP test server).

---

## 6. Security & Prompt-Injection Protections

- **Read-Only Scope:** Agent and tools have zero mutating capabilities (cannot modify orders, payments, riders, or dispatch).
- **Authorization Before Tools:** `SupportService` authorizes the request `order_id` against `UserPrincipal` before running any tool or LLM call. Order IDs mentioned inside `question` text are ignored.
- **No Sensitive Leakage:** Phone numbers, emails, delivery addresses, JWTs, API keys, and payment secrets are omitted from LLM prompts and logs.
- **Sanitization & Input Bounds:** Question trimmed/capped at `500` chars; `SupportPromptSanitizer` removes control chars and logs suspicious injection phrases; `SupportRateLimiter` bounds per-user requests (`30/min`, returning `429`).
- **Post-Generation Grounding Guard (`SupportGroundingGuard`):** Rejects LLM replies that contradict actual `order_status`, claim a rider is assigned when unassigned, invent ETA minutes when unavailable, leak prompt/secret patterns, or exceed length bounds—replacing them with deterministic grounded responses.

---

## 7. Testing Strategy

1. Unit tests: intent classification, selective tool execution, rate limiter, prompt sanitizer, grounding guard, `OpenAiCompatibleLlmClient` (via local embedded HTTP server: 200 valid, timeout, HTTP 500, hallucination rejected), `DelayAnalysisService` (all 7 classifications + confidence + `UNKNOWN`).
2. Integration tests (PostgreSQL 16 + Redis 7 Testcontainers): `SupportToolsIntegrationIT`, `SupportApiAndGroundingIT`, `AdminDelayAnalysisIT`.
3. Regression: Full Phase 1–6 suite (`72` unit + `60` ITs).
