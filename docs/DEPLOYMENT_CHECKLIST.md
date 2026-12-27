# Tomato Live — Deployment Readiness Checklist (`docs/DEPLOYMENT_CHECKLIST.md`)

**Audit Date:** 2026-12-26 (`main`)
**Local Docker Compose (`prod` profile):** **VERIFIED**
**Public Cloud Deployment (Railway `trial` / `$0`, no paid plan):** **DEPLOYED WITH LIMITATIONS** *(see Section 5)*

---

## 1. Minimum Infrastructure Requirements

| Component | Minimum Spec (Single Instance / Eval) | Recommended Starting Spec (Production) |
|---|---|---|
| Backend API (`ttomato-app`) | `1` vCPU, `1 GiB` RAM (measured post-sim idle: `598.5 MiB`), Java 21 JRE Alpine | `2+` replicas behind TLS reverse proxy / LB, `2` vCPU, `2 GiB` RAM each *(requires Redis Pub/Sub SSE & Redis rate limiter before >1 replica)* |
| PostgreSQL | **PostgreSQL 16** (`postgres:16-alpine`), persistent volume (`tomato_postgres_data`) | Managed PostgreSQL 16 with automated backups, PITR, SSL, connection pool sizing (`Hikari max=20` per replica) |
| Redis | **Redis 7** (`redis:7-alpine`, `GEOSEARCH` support required) | Managed Redis 7 in private VPC with `requirepass` / TLS (`REDIS_PASSWORD`), no public port exposure |
| TLS / Ingress | Reverse proxy terminating HTTPS (required for Bearer JWTs & SSE streaming; disable response buffering for `/api/orders/*/track`) | HTTPS + WAF rate limiting on `/api/auth/*`, `/api/orders`, `/api/payments/webhook` |

---

## 2. Deployment Configuration Review

| Item | Current State in Repo | Verification |
|---|---|---|
| `Dockerfile` | Multi-stage Maven build -> `eclipse-temurin:21-jre-alpine`, non-root `tomato` user, `-XX:MaxRAMPercentage=75.0`, built-in `HEALTHCHECK` | **Verified** (`docker compose build --no-cache` passed) |
| `docker-compose.yml` | `postgres` (volume + `pg_isready`), `redis` (`redis-cli ping`), `app` (`depends_on: service_healthy`, `restart: unless-stopped`, default `SPRING_PROFILES_ACTIVE=prod`) | **Verified** (`prod` profile healthy) |
| Required `prod` env vars | `POSTGRES_PASSWORD`, `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `JWT_SECRET` (`>=32` bytes), `PAYMENT_WEBHOOK_SECRET`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `REDIS_HOST` | **Verified** (`StartupSecretsValidator` fails fast if missing/placeholder) |
| Optional env vars | `EVAL_ENABLED` (keep `false` in prod; set `true` only for challenge evaluation), `REDIS_PASSWORD`, `AI_ENABLED`/`AI_API_KEY`/`AI_MODEL`, `SERVER_PORT` (`8080`) | **Verified** |
| Database migrations | Flyway `V1`–`V5` execute automatically on startup (`validate-on-migrate: true`, `ddl-auto: validate`) | **Verified** (empty DB -> `v5` in `0.332s`) |
| Health & readiness probes | `/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness` (`show-details: never` in `prod`) | **Verified** (`200 UP`) |
| Logging | Stdout structured Spring Boot logs (`INFO` root/app, `WARN` SQL in `prod`, zero secrets logged) | **Verified** (`0` secret hits) |
| Graceful shutdown | `AsyncConfig` awaits executor termination (`10s`); `InMemoryTrackingRouter` completes open SSE emitters on `ContextClosedEvent` / `@PreDestroy` | **Verified** |
| Rollback strategy | Pin image digests; keep Flyway migrations strictly additive & backward-compatible (`V1`–`V5`); never edit applied migrations; backup PostgreSQL before releases | Checklist item |

---

## 3. Pre-Launch Public Deployment Checklist

- [ ] Provision managed **PostgreSQL 16** (private network, SSL, daily backups) and **Redis 7** (private network, auth password, TLS).
- [ ] Inject secrets via platform secret manager (never commit `.env`): `DATABASE_PASSWORD`, fresh `>=32`-byte `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET` (configured via environment for challenge evaluation), `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `REDIS_PASSWORD`.
- [ ] Set `SPRING_PROFILES_ACTIVE=prod`.
- [ ] Keep `EVAL_ENABLED=false` for normal production; set `EVAL_ENABLED=true` **only** while an authorized challenge evaluator runs `POST /api/eval/actors`.
- [ ] Configure HTTPS ingress with **SSE buffering disabled** (`X-Accel-Buffering: no` / proxy buffering off) and read timeout `>= 1800s` for `GET /api/orders/{id}/track`.
- [ ] Add gateway/WAF rate limits on `/api/auth/login`, `/api/auth/register`, `/api/orders`, `/api/payments/webhook`, and `/api/eval/actors`.
- [ ] Run automated container & dependency CVE scan (`Trivy` or `OWASP Dependency-Check`) in CI.
- [ ] Smoke-test post-deploy: `GET /actuator/health` -> `200 UP`, `GET /docs` -> `200`, `GET /v3/api-docs` -> `200`.
- [ ] Confirm PostgreSQL persistence survives container restart and `Flyway` stays at `v5` with zero pending migrations.
- [ ] If scaling past `1` API replica, swap `InMemoryTrackingRouter` for Redis Pub/Sub and back `SupportRateLimiter` with Redis first.

---

## 4. Provider-Neutral Startup Command (Docker Compose)

```bash
export SPRING_PROFILES_ACTIVE=prod
export POSTGRES_PASSWORD="<strong-db-password>"
export JWT_SECRET="<cryptographically-random-32+-byte-secret>"
export PAYMENT_WEBHOOK_SECRET="<secret-from-secret-manager>"
export ADMIN_EMAIL="<admin-email>"
export ADMIN_PASSWORD="<strong-admin-password>"
export EVAL_ENABLED=false   # true only during controlled evaluation

docker compose config --quiet
docker compose up --build -d --wait
curl -f http://localhost:8080/actuator/health
```

---

## 5. Active Railway Deployment (`trial` Plan — `$0.00` Invoiced)

- **Project / Environment / Region:** `tomato-live` (`6a8eac35-4b73-4b18-9ebe-05a6bbb35f60`) / `production` / `ams`
- **Workspace Plan:** `trial` (`$5.00` available credit, `$0.00` invoiced, no paid plan attached, `sleepApplication: true` on all services)
- **Public URLs:**
  - **Live Frontend (Vercel):** `https://tomato-live-smoky-two.vercel.app` (`frontend/vercel.json` SPA rewrites + security headers; `VITE_API_BASE_URL` and `VITE_DEMO_MODE=false` configured for Production & Preview)
  - **Backend API:** `https://tomato-live-api-production-ca40bf90.up.railway.app`
  - **Swagger UI:** `https://tomato-live-api-production-ca40bf90.up.railway.app/docs`
  - **OpenAPI JSON:** `https://tomato-live-api-production-ca40bf90.up.railway.app/v3/api-docs` (`29` paths)
  - **Health Check:** `https://tomato-live-api-production-ca40bf90.up.railway.app/actuator/health` (`200`, `{"status":"UP","groups":["liveness","readiness"]}`)
  - **CORS Verified (`8a92a41` / `70d87ee2`):** `CORS_ALLOWED_ORIGINS=https://tomato-live-smoky-two.vercel.app` (rejects wildcard `*` and disallowed origins with `403`). Cross-origin `GET /api/auth/me` (`200`), `POST /api/orders` (`201`), `GET /api/orders/{id}/track` (`200 text/event-stream`), and direct reload `/customer` (`200` + JWT restore) verified in Chrome with `0` CORS errors.
- **Services (exact 3 services, `0.5 GB` RAM / `1 vCPU` cap each):**
  1. `tomato-live-api` — GitHub `swarajborse/Tommato` (`main`, `Dockerfile`, commit `71a96c0` with `PORT` fallback, `watchPatterns: ["src/**", "pom.xml", "Dockerfile"]`)
  2. `Postgres` — `ghcr.io/railwayapp-templates/postgres-ssl:18` (PostgreSQL `18.7`, private `postgres.railway.internal`, `500 MB` persistent volume at `/var/lib/postgresql/data`, zero public exposure)
  3. `Redis` — `redis:7-alpine` (Redis `7.4.12`, private `redis.railway.internal`, `--requirepass`, `--save ""`, `--appendonly no`, `--maxmemory 128mb`, `--maxmemory-policy noeviction`, no extra volume, zero public exposure)
- **Environment Variable Names (values stored strictly in Railway Variables; zero secrets committed):**
  - App & JVM: `SPRING_PROFILES_ACTIVE=prod`, `JAVA_TOOL_OPTIONS` (`-Xmx256m -XX:MaxMetaspaceSize=128m -Xss256k -XX:+UseSerialGC -XX:ReservedCodeCacheSize=48m`), `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=5`, `SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=1`, `SERVER_TOMCAT_THREADS_MAX=30`, `SERVER_TOMCAT_THREADS_MIN_SPARE=4`
  - Postgres: `DATABASE_URL` (`jdbc:postgresql://${{Postgres.PGHOST}}:${{Postgres.PGPORT}}/${{Postgres.PGDATABASE}}`), `DATABASE_USERNAME` (`${{Postgres.PGUSER}}`), `DATABASE_PASSWORD` (`${{Postgres.PGPASSWORD}}`)
  - Redis: `REDIS_HOST` (`${{Redis.REDISHOST}}`), `REDIS_PORT` (`${{Redis.REDISPORT}}`), `REDIS_PASSWORD` (`${{Redis.REDISPASSWORD}}`), `SPRING_DATA_REDIS_USERNAME` (`${{Redis.REDISUSER}}`)
  - Security & Eval: `JWT_SECRET`, `JWT_EXPIRATION`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME`, `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_WEBHOOK_TOLERANCE_SECONDS`, `EVAL_ENABLED=true`, `EVAL_MAX_RIDERS`, `EVAL_MAX_RESTAURANTS`, `EVAL_MAX_CUSTOMERS`, `AI_ENABLED=false`
- **Measured Footprint (idle post-boot, Railway metrics):**
  - `tomato-live-api`: `~365.8 MiB` (`383.6 MB`), `0.0089` vCPU
  - `Postgres`: `~60.0 MiB` (`62.9 MB`), `0.0007` vCPU, `500 MB` volume
  - `Redis`: `~15.1 MiB` (`15.9 MB`), `0.0014` vCPU
  - **Combined:** `~440.9 MiB` RAM (`~0.462 GB` decimal), `~0.0109` vCPU → **`~$4.6–$4.9/mo`** projected if kept running 24/7 idle (close to the `$5.00` credit ceiling; active `1s`/`2s`/`10s` schedulers prevent idle sleep). Services hard-stop when credit expires; persistent Postgres data stays intact.
- **Verified Smoke Test (`2026-12-26`, `ns=rwy0ec643`, no 300-order stress test run):**
  - Flyway `V1`–`V5` applied in `0.269s` on PostgreSQL `18.7`; `Redis` auto-woke from `SLEEPING` to `SUCCESS`.
  - Passed end-to-end over HTTPS: `eval/actors`, `orders` + `Idempotency-Key` replay, `GET /api/orders/{id}`, `payments/initiate` (`201`), `payments/webhook` (bad sig `401`, valid `200`, duplicate retry `200 duplicate:true`), `ACCEPTED` → `READY`, dispatch offer (`1,231 ms`), rider location update, offer accept, live SSE (`snapshot`, `rider_location`, `eta_update`), `PICKED_UP` → `DELIVERED`, and `support/ask` (`DETERMINISTIC_FALLBACK`).
- **Railway Deployment Limitations:**
  - Editing deploy settings/start command opts `Postgres` and `Redis` out of Railway template database support.
  - Flyway `11.7.2` logs a compatibility warning for PostgreSQL `18.7` (latest tested is `17`), though all 5 migrations and Hibernate validation passed.
  - `EVAL_ENABLED=true` is enabled for challenge evaluation — disable outside evaluation windows.
