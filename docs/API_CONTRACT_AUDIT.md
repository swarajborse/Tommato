# Tomato Live — API Contract Audit (`docs/API_CONTRACT_AUDIT.md`)

**Audit Date:** 2026-12-26 (`main`, Phase 11)

> **Global Envelope Convention:** All non-SSE JSON responses use the repository-wide `ApiResponse<T>` envelope:
> - Success: `{ "success": true, "data": { ... }, "timestamp": "2026-12-26T..." }`
> - Error: `{ "success": false, "error": { "code": "...", "message": "...", "details": [...], "timestamp": "...", "path": "..." } }`
>
> Evaluators reading JSON responses must access fields under `data.*` (e.g. `data.id`, `data.status`, `data.total`, `data.offers[]`, `data.riders[]`). Pre-stream SSE errors (`401`/`403`/`404`/`503`) also force `Content-Type: application/json` using this envelope (`GlobalExceptionHandler.java`).

---

## Required Endpoint-by-Endpoint Audit

| Method & Route | Auth / Role | Required Headers & Request Fields | Key Response Fields (`data.*`) | Key Status Codes | Contract Status |
|---|---|---|---|---|---|
| `POST /api/orders` | `CUSTOMER` | `Authorization: Bearer <JWT>`, `Idempotency-Key` (`<=128` chars); body: `restaurant_id`, `items[]` (`item_name`, `quantity`, `unit_price`), `delivery_address`, `delivery_latitude`, `delivery_longitude`, optional `currency` (`INR`) | `id`, `status` (`PLACED`), `total` (server `BigDecimal`), `customer_id`, `restaurant_id`, `currency`, `items[]`, `created_at`, `updated_at` | `201` (created or identical replay), `400` (missing key / validation / inactive restaurant), `401`, `403`, `404`, `409` (`IDEMPOTENCY_CONFLICT`) | **Verified** *(envelope wraps `data.*`; client-supplied `unit_price` provisional)* |
| `POST /api/orders/{id}/status` | `CUSTOMER` (cancel policy), `RESTAURANT` (`ACCEPTED`/`READY`), assigned `RIDER` (`PICKED_UP`/`DELIVERED`), `ADMIN` (reason required) | `Authorization: Bearer <JWT>`; body: `status`, optional `reason` | Full updated `OrderResponse` (`id`, `status`, `assigned_rider_id`, `assigned_at`, ...) | `200`, `400`, `401`, `403`, `404` (non-owning customer/restaurant), `409` (invalid jump / unpaid acceptance `PAYMENT_REQUIRED`) | **Verified** |
| `POST /api/riders/{id}/location` | `RIDER` (own ID only) or `ADMIN` | `Authorization: Bearer <JWT>`; body: `lat` (`[-90,90]`), `lng` (`[-180,180]`), optional `accuracy` (`>0`), optional `timestamp` (ignored for freshness) | `rider_id`, `status` (`AVAILABLE`/`BUSY`/`OFFLINE`), `location_updated`, `last_seen` (server UTC) | `200`, `400`, `401`, `403` (ID spoofing / inactive / non-rider), `503` (Redis unavailable) | **Verified** |
| `POST /api/riders/{id}/offers/{offerId}/accept` | `RIDER` (own offer only) | `Authorization: Bearer <JWT>` | `offer_id`, `order_id`, `rider_id`, `status` (`ACCEPTED`), `order_status`, `responded_at` | `200`, `401`, `403` (spoofed rider/offer), `404`, `409` (`OFFER_EXPIRED` / `DISPATCH_CONFLICT` offline, full capacity, already assigned) | **Verified** |
| `GET /api/orders/{id}` | Owning `CUSTOMER`, owning `RESTAURANT`, assigned `RIDER`, `ADMIN` | `Authorization: Bearer <JWT>` | Full `OrderResponse` | `200`, `401`, `403` (unassigned rider), `404` (non-owning customer/restaurant) | **Verified** |
| `GET /api/orders/{id}/track` | Owning `CUSTOMER`, owning `RESTAURANT`, `ADMIN` (`RIDER` forbidden) | `Authorization: Bearer <JWT>`, `Accept: text/event-stream`, optional `Last-Event-ID: <orderId>:<seq>` | SSE events: `snapshot`, `order_status`, `rider_assigned`, `rider_location`, `eta_update`, `order_delivered`, `order_cancelled`, `heartbeat` | `200` (`text/event-stream`), `401`, `403`, `404`, `503` (SSE cap exceeded) | **Verified (single-instance)** |
| `POST /api/eval/actors` | Public **only** when `EVAL_ENABLED=true` (`404` pre-validation otherwise) | Body: `riders`, `restaurants`, `customers`, `near` (`lat`, `lng`), `rider_capacity` (`1..50`), optional `namespace` | `riders[]` (`id`, `user_id`, `token`, `capacity`, `lat`, `lng`), `restaurants[]` (`id`, `user_id`, `token`, `name`, `lat`, `lng`), `customers[]` (`id`, `user_id`, `token`) | `200`, `400` (bounds/validation), `404` (`EVAL_ENABLED=false`), `503` (Redis unavailable) | **Verified** *(disabled by default)* |
| `GET /api/riders/{id}/offers` | `RIDER` (own ID only) | `Authorization: Bearer <JWT>` | `offers[]` (`offer_id`, `order_id`, `rider_id`, `restaurant_*`, `delivery_*`, `status`, `attempt_number`, `created_at`, `expires_at`) — no customer PII | `200`, `401`, `403` | **Verified** |
| `POST /api/payments/webhook` | Public, authenticated via HMAC-SHA256 signature | `X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256 of '<t>.<rawBody>'>`; raw body: `id`, `type`, `data` (`order_id`, `amount`, optional `currency`, `provider_payment_id`) | `acknowledged`, `duplicate`, `event_id`, `event_type`, `status`, `message` | `200` (processed / duplicate retry / ignored type), `400` (malformed / amount mismatch), `401` (`INVALID_WEBHOOK_SIGNATURE`), `404` (missing order or `PENDING` payment), `409` (`WEBHOOK_PAYLOAD_CONFLICT` / `PAYMENT_CONFLICT`) | **Verified** *(requires `POST /api/payments/initiate` first)* |
| `POST /api/support/ask` | `CUSTOMER`, `RESTAURANT`, `ADMIN` (`RIDER` forbidden) | `Authorization: Bearer <JWT>`; body: `order_id`, `question` (`<=500` chars) | `order_id`, `answer`, `intent`, `order_status`, `eta_minutes`, `eta_available`, `delay_classification`, `response_source`, `sources[]`, `warnings[]` | `200`, `400`, `401`, `403`, `404`, `429` (`TOO_MANY_REQUESTS`) | **Verified** *(external LLM untested; fallback verified)* |
| `GET /docs` | Public | None | `302` -> `/swagger-ui/index.html`; JSON schema at `/v3/api-docs` (`29` paths) | `302` / `200` | **Verified** |

---

## Notable Evaluator Compatibility Findings (No Breaking Changes Made)

1. **`ApiResponse<T>` Envelope (`data.*`):** Uniform across all endpoints per Phase 1's API standard. Do not change silently because existing integration tests and documentation rely on it; evaluators should read `response.data`.
2. **`POST /api/payments/initiate` Precondition:** Phase 3 explicitly prohibits marking missing payment records as paid (`404` when no `PENDING` payment exists). Evaluators must invoke `POST /api/payments/initiate` before sending `payment.succeeded` to `POST /api/payments/webhook`.
3. **Evaluation Hook Feature Flag:** `POST /api/eval/actors` returns `404` by default unless `EVAL_ENABLED=true` is explicitly configured in the evaluator environment.
4. **Additional Helper / Operations Endpoints:**
   - `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me`
   - `POST /api/payments/initiate`, `GET /api/payments/orders/{orderId}`
   - `PATCH /api/riders/me/availability`, `POST /api/riders/{id}/offers/{offerId}/reject`
   - `GET /api/orders/{id}/history`
   - `GET /api/admin/users`, `PATCH /api/admin/users/{userId}/active`, `GET /api/admin/riders/nearby`, `GET /api/admin/dispatch/orders/{orderId}`, `GET /api/admin/orders/{id}/delay-analysis`
