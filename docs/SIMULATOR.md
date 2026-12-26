# Tomato Live HTTP Load Simulator (`tools/simulator/`)

Standalone Python 3 (standard library only — zero external `pip` dependencies) simulator that exercises the real Tomato Live HTTP API end-to-end without touching PostgreSQL or Redis directly.

## Files

- [simulate.py](file:///e:/TTomato/tools/simulator/simulate.py) — full multi-threaded load & lifecycle simulator writing JSON + Markdown reports under `reports/`.
- [sign_webhook.py](file:///e:/TTomato/tools/simulator/sign_webhook.py) — cross-platform raw-body HMAC-SHA256 `X-Signature` generator (and optional sender) for `POST /api/payments/webhook`.

## Workflow Simulated

1. Calls `POST /api/eval/actors` (requires `EVAL_ENABLED=true`) to bootstrap persisted riders, restaurants, customers, real HS256 JWTs, and initial Redis GEO locations/heartbeats.
2. Starts a background rider GPS loop sending `POST /api/riders/{id}/location` every `--location-interval` seconds (default `5.0s`), moving assigned riders along interpolated routes toward restaurant and customer coordinates.
3. Submits `--orders` concurrent orders through:
   - `POST /api/orders` (unique `Idempotency-Key`)
   - `POST /api/payments/initiate` (Phase 3 mock payment initiation contract)
   - `POST /api/payments/webhook` (`payment.succeeded` signed over raw bytes with `PAYMENT_WEBHOOK_SECRET`)
   - `POST /api/orders/{id}/status` (`ACCEPTED` → `READY`)
4. Opens sample SSE streams on `GET /api/orders/{id}/track` (`--sse-samples`).
5. Polls `GET /api/riders/{id}/offers` across active riders, deterministically choosing accept / reject (`--reject-rate`) / let-timeout (`--timeout-rate`) using `--seed`.
6. Progresses accepted orders through movement pings, `PICKED_UP`, and `DELIVERED`.
7. Writes actual measured reports to `reports/sim_report_<UTC_timestamp>.json` and `.md`.

## Prerequisites

- Tomato Live running with `EVAL_ENABLED=true` and matching `PAYMENT_WEBHOOK_SECRET`.
- Python 3.10+.
- Set `PAYMENT_WEBHOOK_SECRET` in your shell environment (never commit real secrets or pass tokens on the command line).

## Example Run (Exact Evaluator Scenario: 100 Riders, 300 Customers, 300 Orders, 120s Window)

### PowerShell (Windows)

```powershell
$env:PAYMENT_WEBHOOK_SECRET = "<your-deployment-webhook-secret>"
python tools/simulator/simulate.py `
  --base-url http://localhost:8080 `
  --riders 100 `
  --restaurants 10 `
  --customers 300 `
  --orders 300 `
  --rider-capacity 2 `
  --location-interval 5 `
  --offer-poll-interval 1 `
  --duration 120 `
  --concurrency 16 `
  --reject-rate 0.10 `
  --timeout-rate 0.05 `
  --sse-samples 5 `
  --seed 42
```

### Bash (Linux / macOS)

```bash
PAYMENT_WEBHOOK_SECRET="<your-deployment-webhook-secret>" \
python3 tools/simulator/simulate.py \
  --base-url http://localhost:8080 \
  --riders 100 \
  --restaurants 10 \
  --customers 300 \
  --orders 300 \
  --rider-capacity 2 \
  --location-interval 5 \
  --duration 120 \
  --concurrency 16 \
  --seed 42
```

## Signing a Payment Webhook Manually

```powershell
$env:PAYMENT_WEBHOOK_SECRET = "<your-deployment-webhook-secret>"
python tools/simulator/sign_webhook.py payload.json http://localhost:8080/api/payments/webhook
```

Or on Bash (`scripts/sign-webhook.sh`):

```bash
PAYMENT_WEBHOOK_SECRET="<your-deployment-webhook-secret>" ./scripts/sign-webhook.sh payload.json http://localhost:8080/api/payments/webhook
```

## Metrics Collected

- Orders created, delivered, failed/incomplete, orders created/sec
- `POST /api/orders/{id}/status (READY)` HTTP latency (p50 / p95 / p99)
- Time from `READY` to first offer (p50 / p95 / p99)
- Time from `READY` to assignment (p50 / p95 / p99)
- Offers seen / accepted / rejected / expired & acceptance rate
- Rider location updates sent / failed / per second
- SSE streams checked & events received
- Overall and per-endpoint HTTP latency (p50 / p95 / p99) and error rate
- Sanitized sample errors (max 25, no JWTs or secrets)

## Honesty & Scope Disclaimer

A 200-order local simulation validates end-to-end correctness and single-instance latency under controlled load; it does **not** prove sustained 50,000 orders/day peak production throughput across multi-region or multi-replica deployments.
