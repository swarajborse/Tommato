# Tomato Live — Frontend

Clean, responsive **React 19 + TypeScript + Vite + Tailwind CSS** dashboard for **Tomato Live**, separated cleanly from the Spring Boot backend (zero backend files modified).

## Tech Stack
- **React 19**, **TypeScript**, **Vite 6**, **Tailwind CSS 4**
- **React Router 7**, **Axios**, **Lucide React**
- **Leaflet + OpenStreetMap** for live delivery & fleet maps

## Project Structure
```text
frontend/
  src/
    components/   # Reusable UI, OrderTimeline, LiveDeliveryMap, SupportChatPanel
    pages/        # Login, Customer, Restaurant, Rider, Admin dashboards
    layouts/      # Responsive DashboardLayout (sidebar + topbar + Demo banner)
    services/     # Centralized Axios client, auth/order/rider/support/admin/SSE/demoStore
    hooks/        # useOrderTracking (SSE + Demo), useTrackedOrders
    types/        # Exact TypeScript mirrors of backend ApiResponse<T> & DTOs
    context/      # AuthContext (sessionStorage JWT), ToastContext
    utils/        # Formatters, state machine transition guards, storage helpers
```

## Quick Start

### 1. Install dependencies
```bash
cd frontend
npm install
```

### 2. Configure environment
```bash
cp .env.example .env.local
```

| Variable | Default | Purpose |
|---|---|---|
| `VITE_API_BASE_URL` | *(empty)* | Leave empty during dev so Vite proxies `/api` without CORS. Set only when your backend or reverse proxy allows cross-origin requests. |
| `VITE_API_PROXY_TARGET` | `http://localhost:8080` | Upstream Spring Boot server for the Vite dev proxy (`npm run dev`). Set to `https://tomato-live-api-production-ca40bf90.up.railway.app` to target the live Railway backend directly. |
| `VITE_DEMO_MODE` | `false` | Set `true` to open in interactive **Demo Mode** (mock data) by default. Users can also click any Demo card on `/login`. |

### 3. Run Frontend Only (Demo Mode — no backend required)
```bash
npm run dev
```
Open `http://localhost:5173`, then pick **Customer / Restaurant / Rider / Admin Demo** (clearly badged **DEMO MODE — Mock Data** with an instant role switcher and reset button).

### 4. Run Frontend + Local Backend Together
In terminal 1 (repo root):
```bash
docker compose up -d postgres redis
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```
In terminal 2 (`frontend/`):
```bash
# Ensure VITE_API_BASE_URL= and VITE_API_PROXY_TARGET=http://localhost:8080 in .env.local
npm run dev
```

### 5. Run Against the Deployed Railway Backend
Set in `frontend/.env.local`:
```env
VITE_API_BASE_URL=
VITE_API_PROXY_TARGET=https://tomato-live-api-production-ca40bf90.up.railway.app
```
Restart `npm run dev`. Vite proxies `/api` server-side to Railway, avoiding browser CORS errors without modifying the backend.

## Build & Typecheck
```bash
npm run typecheck
npm run build
npm run preview
```

## Verified Backend API Integrations
All requests unwrap the backend `ApiResponse<T>` envelope (`{ success, data, error, timestamp }`):

| Endpoint | Used In |
|---|---|
| `POST /api/auth/login`, `POST /api/auth/register`, `GET /api/auth/me` | Auth & role redirect |
| `GET /api/customers/me`, `GET /api/restaurants/me`, `GET /api/riders/me` | Profile resolution |
| `POST /api/orders` (`Idempotency-Key`) | Customer order placement |
| `GET /api/orders/:id`, `GET /api/orders/:id/history` | Order details, UUID lookup & timeline |
| `POST /api/orders/:id/status` | Role-guarded transitions (`ACCEPT`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`) |
| `POST /api/payments/initiate`, `GET /api/payments/orders/:orderId` | Payment initiation & status |
| `GET /api/orders/:id/track` | Authenticated `fetch()` `ReadableStream` SSE tracking (with `Last-Event-ID` reconnect) |
| `PATCH /api/riders/me/availability`, `POST /api/riders/:id/location` | Rider online/offline toggle & 5s GPS simulator |
| `GET /api/riders/:id/offers`, `POST .../accept`, `POST .../reject` | Dispatch offers & atomic acceptance |
| `POST /api/support/ask` | Grounded AI support chat |
| `GET /api/admin/users`, `PATCH /api/admin/users/:userId/active` | User governance |
| `GET /api/admin/riders/nearby` | Live Redis GEO fleet table & map |
| `GET /api/admin/dispatch/orders/:orderId`, `GET /api/admin/orders/:id/delay-analysis` | Dispatch monitor & delay classification |

## Demo Mode vs Live Mode
- **Live Mode (`Live API` badge):** Calls the real Spring Boot backend over `/api` (via Vite dev proxy or `VITE_API_BASE_URL`), stores the real HS256 JWT in `sessionStorage`, streams real SSE updates via `fetch()` + `ReadableStream`, and never shows fabricated records.
- **Demo Mode (`DEMO MODE — Mock Data` banner):** Uses the in-memory `src/services/demoStore.ts` dataset with zero backend requests so all four dashboards, simulated 5s GPS movement, and instant payment settlement can be explored offline.

## Phase 14 Verified Results
- Live Railway HTTP/SSE integration (`run=48d52f`): **`46 PASS` / `0 FAIL` / `0 BLOCKED`**
- `npm run typecheck`: **PASS (`0` errors)** · `npm run build`: **PASS (`3.19s`, `JS 611.70 kB` / `187.12 kB` gzip)**
- Live Chrome QA (Customer & Rider across `390px`/`768px`/`1280px`): **`0` unexpected console/HTTP errors**, **`0` React warnings**
- Full audit report: [`../docs/PHASE_14_LIVE_INTEGRATION_AUDIT.md`](../docs/PHASE_14_LIVE_INTEGRATION_AUDIT.md)

## Security & Architecture Notes
- **JWT Storage:** Stored in `sessionStorage` (cleared when the browser tab closes, never written to URL query parameters or console logs). Standard browser `EventSource` cannot send `Authorization` headers, so SSE uses `fetch()` + `ReadableStream` with `Authorization: Bearer <jwt>`.
- **No Fake Data in Live Mode:** Because the backend does not expose bulk list routes (`GET /api/orders`, `GET /api/restaurants`), Live Mode saves created/looked-up order UUIDs in `localStorage` and lets users inspect any authorized order directly via `GET /api/orders/:id`. Mock records appear **only** when **Demo Mode** is explicitly active.
- **CORS in Production:** The backend enforces an explicit allowlist via `CORS_ALLOWED_ORIGINS` (wildcard `*` rejected). Production is deployed on Vercel at `https://tomato-live-smoky-two.vercel.app` with `VITE_API_BASE_URL=https://tomato-live-api-production-ca40bf90.up.railway.app` and `CORS_ALLOWED_ORIGINS=https://tomato-live-smoky-two.vercel.app` on Railway; cross-origin JWT auth and `fetch()` SSE streaming are verified end-to-end.
- **Payment Settlement:** Payment completion occurs exclusively through signed `POST /api/payments/webhook` events on the backend (the browser never holds the webhook signing secret). In Demo Mode, a clearly labeled simulated settlement button is provided.
