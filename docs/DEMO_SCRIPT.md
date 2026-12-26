# Tomato Live — 5-Minute Live Demo Script (`docs/DEMO_SCRIPT.md`)

Run against a local Docker Compose `prod` stack (`EVAL_ENABLED=true`, `PAYMENT_WEBHOOK_SECRET` set in shell env). Replace `<HOST>` with `http://localhost:8080` (or `http://localhost:18080` if port `8080` is busy).

---

### Startup Prep (before the timer starts)
```powershell
$env:POSTGRES_PASSWORD="<local-db-password>"
$env:JWT_SECRET="<at-least-32-byte-secret>"
$env:PAYMENT_WEBHOOK_SECRET="<your-webhook-secret>"
$env:ADMIN_EMAIL="admin@local.tomatolive.test"
$env:ADMIN_PASSWORD="<strong-admin-password>"
$env:EVAL_ENABLED="true"
docker compose up --build -d --wait
```
Open `<HOST>/docs` in a browser tab (Swagger UI).

---

### 0:00–0:30 — Problem & Architecture
Show `<HOST>/actuator/health` (`200 UP`) and walk through the pipeline in `README.md`:
> `Client -> Order API -> PostgreSQL Transactional Outbox -> Async Dispatch Worker -> Redis GEO -> PostgreSQL Offer/Capacity Management -> SSE Tracking Gateway`

### 0:30–1:15 — Eval Actors, Order Creation & Signed Payment
```powershell
# 1. Provision 3 riders (capacity=2), 1 restaurant, 2 customers (real HS256 JWTs + Redis GEO seeded)
curl.exe -sS -X POST "<HOST>/api/eval/actors" -H "Content-Type: application/json" `
  -d '{"riders":3,"restaurants":1,"customers":2,"near":{"lat":19.8762,"lng":75.3433},"rider_capacity":2,"namespace":"demo"}'

# 2. Place idempotent order as Customer 1 (replaying same Idempotency-Key returns same UUID; altering body -> 409)
curl.exe -sS -X POST "<HOST>/api/orders" `
  -H "Authorization: Bearer <CUST1_JWT>" -H "Idempotency-Key: demo-ord-1" -H "Content-Type: application/json" `
  -d '{"restaurant_id":"<REST_ID>","items":[{"item_name":"Paneer Pizza","quantity":2,"unit_price":250.00}],"delivery_address":"Demo Road 1","delivery_latitude":19.885,"delivery_longitude":75.355}'

# 3. Initiate PENDING payment, then send raw-body HMAC-SHA256 signed webhook (python signer works cross-platform)
curl.exe -sS -X POST "<HOST>/api/payments/initiate" `
  -H "Authorization: Bearer <CUST1_JWT>" -H "Content-Type: application/json" `
  -d '{"order_id":"<ORDER_ID>"}'

python tools/simulator/sign_webhook.py payload.json "<HOST>/api/payments/webhook"
```
Highlight: tampered body or expired timestamp -> `401`; identical retry -> `200 duplicate:true`; reused event ID with different payload -> `409`.

### 1:15–2:00 — Restaurant Accepts & Marks Order `READY`
```powershell
curl.exe -sS -X POST "<HOST>/api/orders/<ORDER_ID>/status" `
  -H "Authorization: Bearer <REST_JWT>" -H "Content-Type: application/json" `
  -d '{"status":"ACCEPTED","reason":"Preparing"}'

curl.exe -sS -X POST "<HOST>/api/orders/<ORDER_ID>/status" `
  -H "Authorization: Bearer <REST_JWT>" -H "Content-Type: application/json" `
  -d '{"status":"READY","reason":"Packed for pickup"}'
```
Point out: `READY` writes the outbox row and returns immediately without calling Redis GEO in the HTTP thread.

### 2:00–2:45 — Nearest Rider Receives Offer & Accepts Atomically
```powershell
curl.exe -sS "<HOST>/api/riders/<RIDER_ID>/offers" -H "Authorization: Bearer <RIDER_JWT>"
curl.exe -sS -X POST "<HOST>/api/riders/<RIDER_ID>/offers/<OFFER_ID>/accept" -H "Authorization: Bearer <RIDER_JWT>"
```
Highlight: atomic row locking (`orders -> dispatch_workflows -> dispatch_offers -> riders`), partial unique indexes, and server-side expiry check (`409 OFFER_EXPIRED` after 30s).

### 2:45–3:30 — Live Rider GPS Updates & SSE Stream
In Terminal 2 (open earlier for full stream):
```powershell
curl.exe -N "<HOST>/api/orders/<ORDER_ID>/track" `
  -H "Authorization: Bearer <CUST1_JWT>" -H "Accept: text/event-stream"
```
In Terminal 1:
```powershell
curl.exe -sS -X POST "<HOST>/api/riders/<RIDER_ID>/location" `
  -H "Authorization: Bearer <RIDER_JWT>" -H "Content-Type: application/json" `
  -d '{"lat":19.880,"lng":75.349,"accuracy":5.0}'

curl.exe -sS -X POST "<HOST>/api/orders/<ORDER_ID>/status" `
  -H "Authorization: Bearer <RIDER_JWT>" -H "Content-Type: application/json" `
  -d '{"status":"PICKED_UP","reason":"Picked up"}'

curl.exe -sS -X POST "<HOST>/api/orders/<ORDER_ID>/status" `
  -H "Authorization: Bearer <RIDER_JWT>" -H "Content-Type: application/json" `
  -d '{"status":"DELIVERED","reason":"Delivered"}'
```
Show Terminal 2 streaming `snapshot`, `order_status`, `rider_assigned`, `rider_location`, `eta_update`, and `order_delivered` (and note `otherCustomer` gets `404` pre-stream).

### 3:30–4:15 — Concurrency & Capacity Protection
Reference `src/test/java/com/tomato/dispatch/DispatchConcurrencyIT.java` (7 scenarios) and `src/main/resources/db/migration/V5__dispatch_engine.sql` (`uq_dispatch_offers_one_pending_per_order`, `uq_dispatch_offers_one_accepted_per_order`) plus `V4` (`CHECK (assigned_order_count <= capacity)`).

### 4:15–5:00 — AI Support & Simulation Evidence
```powershell
curl.exe -sS -X POST "<HOST>/api/support/ask" `
  -H "Authorization: Bearer <CUST1_JWT>" -H "Content-Type: application/json" `
  -d '{"order_id":"<ORDER_ID>","question":"Where is my order?"}'
```
Close by opening [reports/sim_report_20261226_112340.md](../reports/sim_report_20261226_112340.md) (`300/300` delivered in `80.56 s`, `11,259/0` HTTP requests, `0` duplicate assignments, `0` capacity violations).

### Cleanup
```powershell
docker compose down
```
