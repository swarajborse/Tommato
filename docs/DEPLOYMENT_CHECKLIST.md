# Tomato Live — Deployment Readiness Checklist (`docs/DEPLOYMENT_CHECKLIST.md`)

**Audit Date:** 2026-12-26 (`main`, Phase 12)  
**Local Docker Compose (`prod` profile):** **VERIFIED**  
**Public Cloud Deployment:** **NOT DEPLOYED** *(no cloud provider, credentials, or domain configured in this workspace)*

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
