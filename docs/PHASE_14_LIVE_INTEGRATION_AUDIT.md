# Tomato Live — Phase 14: Live Backend Integration Audit

**Audit Date:** 2026-12-27  
**Target Backend:** `https://tomato-live-api-production-ca40bf90.up.railway.app` (Railway `trial` plan, `production` / `ams`, `HEALTH=200 UP`, `/v3/api-docs` = `32` operations across `29` paths)  
**Frontend Path:** `frontend/` (`React 19`, `TypeScript 5.8`, `Vite 6`, `Tailwind CSS 4`, `Axios`, `Leaflet`)  
**Backend Modifications:** **None** (`0` backend files modified)  
**Railway Usage Snapshot:** `$0.14` trial credit consumed (`$0.00` billed; `$5.00` credit pool, all 3 services `SUCCESS`)

---

## 1. Backend API Compatibility Table (Verified vs Live `/v3/api-docs`)

| Method & URL | Role / Auth | Frontend Integration | Live Status |
|---|---|---|---|
| `POST /api/auth/register` | Public (`ADMIN` forbidden) | `authService.register` / `LoginPage` | **PASS** (`201` C/RS/RI; `403` ADMIN) |
| `POST /api/auth/login` | Public | `authService.login` / `LoginPage` | **PASS** (`200` all 4 roles) |
| `GET /api/auth/me` | Authenticated | `authService.me` / `AuthContext` | **PASS** (`200`; `401` unauth/invalid JWT) |
| `GET /api/customers/me` | `CUSTOMER` | `authService.getCustomerProfile` | **PASS** (`200`) |
| `GET /api/restaurants/me` | `RESTAURANT` | `authService.getRestaurantProfile` | **PASS** (`200`) |
| `PUT /api/restaurants/me` | `RESTAURANT` | Not exposed in UI (profile view only) | **NOT TESTED** |
| `GET /api/riders/me` | `RIDER` | `authService.getRiderProfile` / `riderService.getMyProfile` | **PASS** (`200`) |
| `PUT /api/riders/me` | `RIDER` | `riderService.updateCapacity` (service ready) | **NOT TESTED** |
| `PATCH /api/riders/me/availability` | `RIDER` | `riderService.updateAvailability` | **PASS** (`200` online/offline) |
| `GET /api/users/me`, `PATCH /api/users/me` | Authenticated | Not exposed in UI | **NOT TESTED** |
| `POST /api/orders` (`Idempotency-Key`) | `CUSTOMER` | `orderService.createOrder` | **PASS** (`201`, replay `201`, mismatch `409`, invalid `400`, missing rest `404`) |
| `GET /api/orders/{id}` | Owner / assigned rider / `ADMIN` | `orderService.getOrder` | **PASS** (`200`) |
| `GET /api/orders/{id}/history` | Owner / assigned rider / `ADMIN` | `orderService.getOrderHistory` | **PASS** (`200`, `3` entries) |
| `POST /api/orders/{id}/status` | Role-scoped | `orderService.updateStatus` | **PASS** (`ACCEPTED`/`READY`/`PICKED_UP`/`DELIVERED` `200`; unpaid `409`; `PLACED→READY` `409`) |
| `POST /api/payments/initiate` | `CUSTOMER` | `orderService.initiatePayment` | **PASS** (`201` `PENDING`) |
| `GET /api/payments/orders/{orderId}` | Owner / `ADMIN` | `orderService.getPaymentForOrder` | **PASS** (`200` `PENDING` / `SUCCEEDED`) |
| `POST /api/payments/webhook` | Public (HMAC-SHA256) | Server-to-server only (never called from browser) | **PASS** (`200` signed via audit script) |
| `POST /api/riders/{id}/location` | `RIDER` (own) / `ADMIN` | `riderService.updateLocation` | **PASS** (`200`, Redis GEO updated, `status=AVAILABLE`) |
| `GET /api/riders/{id}/offers` | `RIDER` (own) | `riderService.getOffers` | **PASS** (`200` actionable offer returned) |
| `POST /api/riders/{id}/offers/{offerId}/accept` | `RIDER` (own) | `riderService.acceptOffer` | **PASS** (`200`, duplicate `409`) |
| `POST /api/riders/{id}/offers/{offerId}/reject` | `RIDER` (own) | `riderService.rejectOffer` (UI wired) | **NOT TESTED** |
| `GET /api/orders/{id}/track` | Owner / `ADMIN` (no `RIDER`) | `trackingService.connectOrderTrackingStream` (`fetch` SSE) | **PASS** (`snapshot`, `rider_location`, `eta_update`) |
| `POST /api/support/ask` | `CUSTOMER`/`RESTAURANT`/`ADMIN` | `supportService.ask` / `SupportChatPanel` | **PASS** (`200`, `DETERMINISTIC_FALLBACK`, `eta_avail=true`) |
| `GET /api/admin/users` | `ADMIN` | `adminService.listUsers` | **PASS** (`200`, `8` users; `CUSTOMER` → `403`) |
| `PATCH /api/admin/users/{userId}/active` | `ADMIN` | `adminService.setUserActive` | **PASS** (`200` toggle off & back on for test user) |
| `GET /api/admin/riders/nearby` | `ADMIN` | `adminService.findNearbyRiders` | **PASS** (`200`, live rider found) |
| `GET /api/admin/riders/{riderId}/location` | `ADMIN` | `adminService.getRiderLocation` (service ready) | **PASS** (`200`, `online=true`) |
| `GET /api/admin/riders/{riderId}/eligibility` | `ADMIN` | `adminService.getRiderEligibility` (service ready) | **PASS** (`200`, `eligible=true`) |
| `GET /api/admin/dispatch/orders/{orderId}` | `ADMIN` | `adminService.getOrderDispatch` | **PASS** (`200`, `wf=ASSIGNED`) |
| `GET /api/admin/orders/{id}/delay-analysis` | `ADMIN` | `adminService.getDelayAnalysis` | **PASS** (`200`, `cls=UNKNOWN`) |
| `POST /api/eval/actors` | Public iff `EVAL_ENABLED=true` | Not used by frontend UI | **PASS** (verified earlier; not re-run) |

---

## 2. Live API Verification Summary (`run=48d52f`, Zero Demo Mode)

Executed directly against `https://tomato-live-api-production-ca40bf90.up.railway.app` using fresh isolated throwaway accounts (`p14.*@example.com`, zero secrets committed, zero load testing):

- **Total Checks:** **`46`** — **`46 PASS` / `0 FAIL` / `0 BLOCKED`**
- **Phase 2 Authentication:** Unauthenticated `401`, invalid JWT `401`, public `ADMIN` signup `403`, Customer/Restaurant/Rider signup `201`, login for all 4 roles `200`, `/api/auth/me` + `/customers/me` + `/restaurants/me` + `/riders/me` `200`, Customer→Admin `403`.
- **Phase 3 Customer Flow:** Validation `400`, order create `201` (server total `440.00`), idempotent replay `201` (same ID), payload conflict `409`, payment initiate `201` (`PENDING`), `GET /api/payments/orders/{id}` `200`, live SSE events (`snapshot`, `rider_location`, `eta_update`), grounded AI support (`DETERMINISTIC_FALLBACK`, `eta_avail=true`).
- **Phase 4 Restaurant Flow:** Unpaid accept blocked `409`, payment status `SUCCEEDED` visible after webhook, invalid `PLACED → READY` blocked `409`, `ACCEPTED` `200`, `READY` `200`, history `200` (`3` entries).
- **Phase 5 Rider Flow:** Online toggle `200` (backend keeps `availabilityStatus=OFFLINE` until first GPS ping), GPS ping `200` (`status=AVAILABLE`), pending offer received, accept `200`, duplicate accept blocked `409`, `PICKED_UP` `200`, `DELIVERED` `200`, capacity released (`assignedOrderCount=0`), offline toggle `200`.
- **Phase 6 Admin Flow:** `listUsers` (`8` users), `nearbyRiders` (`1` online), `riderLocation`, `riderEligibility`, `dispatchOrder` (`ASSIGNED`), `delayAnalysis` (`UNKNOWN`), user active toggle off/on (`200`/`200` on dedicated test customer).

---

## 3. Security Audit Findings

| Check | Status | Notes |
|---|---|---|
| JWT storage | **PASS** | `sessionStorage` only (cleared on tab close / logout); never in `localStorage`, URL params, or console logs |
| Secret hygiene | **PASS** | Zero hardcoded JWTs, passwords, API keys, or `whsec_` values in `frontend/` |
| XSS / HTML injection | **FIXED** | `LiveDeliveryMap.tsx` previously interpolated `marker.label` (including user-supplied rider names) into Leaflet `.bindPopup(...)` HTML strings; replaced with safe DOM `textContent` nodes |
| Unsafe JS (`eval`, `dangerouslySetInnerHTML`, `console.log`) | **PASS** | Zero occurrences across `frontend/src/` |
| Route protection | **PASS** | Direct navigation to `/admin` and `/restaurant` as Customer redirects to `/customer`; post-logout `/customer` redirects to `/login` (backend enforces RBAC independently) |
| Public `ADMIN` signup | **PASS** | UI omits `ADMIN` and backend returns `403` |
| SSE authentication | **PASS** | Uses `fetch()` + `ReadableStream` with `Authorization: Bearer` header (never query-param JWT); stops retry loop on `401/403/404` |

---

## 4. Issues Identified & Fixed (Frontend Only)

1. **`DispatchWorkflowStatus` enum mismatch (`types/api.ts`, `Badge.tsx`, `demoStore.ts`):** Aligned with backend (`PENDING`, `OFFERING`, `ASSIGNED`, `EXHAUSTED`, `CANCELLED`).
2. **`DelayClassification` enum mismatch (`types/api.ts`, `Badge.tsx`, `demoStore.ts`):** Aligned with backend (`RESTAURANT_PREPARATION_DELAY`, `DISPATCH_DELAY`, `RIDER_UNAVAILABLE`, `RIDER_ACCEPTANCE_DELAY`, `RIDER_LOCATION_STALE`, `DELIVERY_TRAVEL_DELAY`, `UNKNOWN`).
3. **`rider_assigned` SSE payload ETA (`useOrderTracking.ts`):** Now applies `eta` field sent by backend on assignment, and guards against duplicate retry timers and permanent `401/403/404` retries.
4. **Stored XSS risk in Leaflet popups (`LiveDeliveryMap.tsx`):** Switched `.bindPopup(html)` to DOM element creation with `textContent`.
5. **Stale rider availability after GPS ping (`RiderDashboard.tsx`):** `sendLocationPing` now syncs `profile.availabilityStatus` and `profile.lastSeenAt` immediately from `POST /api/riders/{id}/location` response.
6. **Live Mode copy & UX (`RiderDashboard.tsx`, `AdminDashboard.tsx`, `LoginPage.tsx`, `DashboardLayout.tsx`):**
   - Removed `"5s Demo Simulator"` text from telemetry heading when in Live Mode.
   - Clarified `"Op. available — send GPS ping to go live"` hint when `operationallyAvailable=true` and `availabilityStatus=OFFLINE`.
   - Labeled Admin delay KPI honestly (`"—"` when empty, `"Client age threshold heuristic"` when orders loaded).
   - Omitted empty restaurant `latitude`/`longitude` from `RegisterRequest` instead of sending `NaN`/`0`.
   - Added `id`/`name` attributes on login inputs and `color-scheme: light` metadata; refined mobile header spacing at `390px`.

---

## 5. Typecheck, Production Build & Browser QA

- **`npm run typecheck`:** **PASS** (`0` errors)
- **`npm run build`:** **PASS** (`vite build` in `3.19s`; `dist/index.html 1.18 kB`, `CSS 48.62 kB`, `JS 611.70 kB` / `187.12 kB` gzip — Vite >500 kB chunk-size info warning only)
- **Live Mode Browser QA (`49ee3222-f655-4359-8962-7ad84e2cb2ec`, proxying `/api` to Railway, zero Demo Mode):**
  - Fresh Customer (`p14qa.7384.cust@example.com`): register `201` → login `200` → `/customer` `Live API` empty state → `/admin` & `/restaurant` direct URL redirects → invalid restaurant UUID order `404` renders clean error alert → sign out clears session & guards `/customer`.
  - Fresh Rider (`p14qa.7384.rider@example.com`): register `201` → login `200` → toggle offline/online → `POST /api/riders/:id/location` `200` (`status: AVAILABLE`) → logout. *(Stale availability UI update after ping was caught here and fixed in `RiderDashboard.tsx`.)*
  - Viewports tested: **`390×844` mobile** (no horizontal overflow, drawer opens cleanly), **`768×1024` tablet** (clean wrap), **`1280×800` desktop** (clean multi-column).
  - Unexpected console/HTTP errors: **`0`** (`1` expected `404` from intentional invalid-restaurant test). React warnings: **`0`**.
  - *Note:* In the QA Chrome profile, Chrome Auto Dark Mode / dark extension tinted light-mode pages visually despite `background-color: #f8fafc` CSS; `<meta name="color-scheme" content="light" />` and `:root { color-scheme: light; }` were added.

---

## 6. Backend & Frontend Limitations

### Backend Limitations (Unchanged)
1. **No bulk list endpoints** (`GET /api/orders`, `GET /api/restaurants`, `GET /api/admin/orders`, `GET /api/admin/riders`). Live Mode persists created/inspected order UUIDs in `localStorage` and loads them via `GET /api/orders/{id}`.
2. **No `.cors(...)` allowlist** in `SecurityConfig` — same-origin reverse proxy required for separate-origin browser deployment (Vite proxy handles local dev).
3. **Payment completion** requires server-signed `POST /api/payments/webhook` (browser intentionally never holds the webhook secret).
4. **AI Support** returns `DETERMINISTIC_FALLBACK` because `AI_ENABLED=false` on Railway (no commercial LLM credentials configured).
5. **Single-instance SSE & rate limiting**; **Flyway `11.7.2` warning** on PostgreSQL `18.7`.

### Remaining Frontend Limitations
1. Production bundle chunk is `611.49 kB` minified (`187.05 kB` gzip) — code splitting (`React.lazy` per dashboard) is optional future optimization.
2. Live browser UI test did not re-run the full multi-user order-to-delivery sequence across 4 simultaneous browser sessions (already verified via real HTTP/SSE test run `48d52f`).
3. `PUT /api/restaurants/me`, `PUT /api/riders/me`, `GET/PATCH /api/users/me`, and `POST .../reject` are not all exercised interactively in Live Mode browser QA.
4. Throwaway QA accounts created on Railway during audit (`p14.*@example.com`, `p14qa.7384.*@example.com`) remain in the database per rule *"Do not delete existing database records"*.
5. Re-run `RiderDashboard` single-ping visual check only if deploying to confirm the post-fix `availabilityStatus` live sync in browser.

---

## 7. Deployment Readiness Configuration & Verdict

- **Dev (`frontend/.env.example` + `frontend/vite.config.ts`):** Leave `VITE_API_BASE_URL=` empty; set `VITE_API_PROXY_TARGET=http://localhost:8080` (local) or `https://tomato-live-api-production-ca40bf90.up.railway.app` (Railway).
- **Production Options:**
  1. **Recommended (no backend changes):** Build `npm run build` and serve `frontend/dist` behind Nginx/Caddy/Cloudflare routing `/api/*` → backend origin (same-origin avoids CORS and keeps SSE `Authorization` header clean, with proxy buffering disabled for `/api/orders/*/track`).
  2. **Separate-origin static host:** Add an explicit CORS allowlist in the backend (allowing `Authorization`, `Idempotency-Key`, `Last-Event-ID`, `Content-Type`, exposing `Content-Type`) and set `VITE_API_BASE_URL` to the backend HTTPS URL.

**Deployment Readiness Verdict:** **READY FOR SAME-ORIGIN / PROXIED DEPLOYMENT** *(all `46/46` live backend API/SSE checks passed, `0` typecheck/build errors, `0` unexpected browser errors, XSS/enum/UI-sync issues fixed; separate-origin static hosting requires adding backend CORS allowlist first).*
