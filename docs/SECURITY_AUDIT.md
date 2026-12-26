# Tomato Live — Security Audit (`docs/SECURITY_AUDIT.md`)

**Audit Date:** 2026-12-26  
**Audited Revision:** `main` (Phase 8 evaluation build)

---

## 1. Security Control Verification

| Control | Implementation | Finding / Status |
|---|---|---|
| **JWT signature, issuer & expiry** | `JwtService` (JJWT `0.12.7`, HS256, `>= 32-byte` secret check at startup & constructor), `JwtAuthenticationFilter` | **PASS** — validates signature, `iss=tomato-live`, `exp`, required claims, active user status, and matching DB role/email on every request. |
| **BCrypt password hashing** | `SecurityConfig.passwordEncoder()` (`BCryptPasswordEncoder`), `AuthService`, `AdminBootstrapService`, `EvalActorService` | **PASS** — no plaintext passwords stored, returned, or logged. |
| **Role-based access control (RBAC)** | `SecurityConfig` URL matchers + `@EnableMethodSecurity` + `@PreAuthorize` across controllers | **PASS** — strict `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` boundaries; public registration rejects `ADMIN` (`403`). |
| **Order ownership & non-disclosure** | `OrderService`, `OrderStatusService`, `OrderTrackingAuthorizationService`, `SupportService` | **PASS** — non-owning customers/restaurants receive `404`; unassigned/unauthorized riders receive `403`. |
| **Rider ownership / spoofing protection** | `RiderLocationService`, `RiderOfferService` | **PASS** — riders can only update their own GPS location and view/accept/reject their own offers (`403` on ID mismatch). |
| **Restaurant ownership** | `OrderStatusService`, `OrderService` | **PASS** — restaurants can only inspect and transition (`ACCEPTED`, `READY`) orders belonging to their own restaurant. |
| **Admin-only endpoints** | `/api/admin/**` (`hasRole('ADMIN')`) | **PASS** — user mgmt, rider GEO inspection, dispatch inspection, and delay analysis require `ADMIN`. |
| **Evaluation endpoint feature flag** | `EvalController` (`tomato.eval.enabled` default `false`) | **PASS** — returns `404` before Bean Validation even on empty/malformed payloads when disabled; startup logs `WARN` when enabled. |
| **Payment webhook HMAC & replay** | `PaymentWebhookController` (`byte[] rawBody`), `WebhookSignatureService` (`HmacSHA256`, `MessageDigest.isEqual`), `WebhookProcessingTxService` | **PASS** — constant-time verification over `<t>.<rawBody>`, timestamp tolerance (`300s`), durable event ID uniqueness, payload-conflict `409`, requires existing `PENDING` payment record. |
| **Input validation** | Jakarta Bean Validation + `OrderPricingService` (`BigDecimal`) + finite coordinate checks | **PASS** — rejects NaN/Infinity, out-of-range lat/lng, negative quantities/prices, oversized questions, excess eval counts. |
| **SQL injection protection** | Spring Data JPA derived/parameterized JPQL & bound native queries (`:id`, `:now`, `:batchLimit`) | **PASS** — zero string-concatenated SQL queries. |
| **Error handling / no stack leaks** | `GlobalExceptionHandler`, `server.error.include-stacktrace: never` | **PASS** — consistent `ApiResponse` JSON envelope; pre-stream SSE errors also forced to JSON. |
| **AI prompt-injection & grounding** | `SupportPromptSanitizer`, `SupportGroundingGuard` (regex), `SupportRateLimiter` (`30/min/user`) | **PASS** — read-only tools, auth before tool execution, embedded order IDs ignored, LLM skipped when injection detected, regex guard catches status/ETA/rider hallucinations and secret leak patterns. |
| **SSE authorization** | `OrderTrackingController` / `OrderTrackingAuthorizationService` | **PASS** — pre-stream auth (`401`/`403`/`404`), per-order routing, zero cross-customer leakage. Browser guidance uses `fetch()` streaming with `Authorization` header (no query-param JWTs). |
| **Secret & log hygiene** | `.gitignore` excludes `.env*` (except `.env.example`), `StartupSecretsValidator` blocks placeholders in `prod` | **PASS** — `git grep` secret scan confirmed zero committed `.env` files, API keys, private keys, or live webhook secrets. Only leak-detection regex literal in `SupportGroundingGuard.java:22` matched `whsec_`. |
| **Container hardening** | `Dockerfile` multi-stage build, non-root `tomato` user, Alpine JRE 21 | **PASS** — no secrets baked into image layers; logs written to stdout. |

---

## 2. Dependency Inventory & Vulnerability Check Note

Inspected compile dependency tree via `.\mvnw.cmd -B dependency:tree "-Dscope=compile" "-DoutputFile=target/dependency-tree.txt"`:
- `spring-boot-starter-parent`: `3.5.7` (latest patched 3.5.x line at project baseline)
- `spring-security-config` / `spring-security-web`: `6.5.6`
- `tomcat-embed-core`: `10.1.48`
- `spring-webmvc` / `spring-web`: `6.2.12`
- `hibernate-core`: `6.6.33.Final`
- `flyway-core` / `flyway-database-postgresql`: `11.7.2`
- `jjwt-api`: `0.12.7`
- `jackson-datatype-*`: `2.19.2`
- `lettuce-core`: `6.6.0.RELEASE` (`netty-handler`: `4.1.128.Final`)
- `springdoc-openapi-starter-webmvc-ui`: `2.8.13` (`swagger-ui`: `5.28.1`)
- `logback-classic`: `1.5.20`

**Tooling limitation (honest note):** Neither `org.owasp:dependency-check-maven` (requires NVD API key + large local CVE database download) nor Trivy/Snyk CLI is installed in this environment, so automated CVE database matching was **not** executed. Run Trivy or OWASP Dependency-Check in CI prior to public production deployment. Note also that `lettuce-core:6.6.0.RELEASE` pulls transitive `redis-authx-core:0.1.1-beta2`.

---

## 3. Findings & Mitigations Applied in Phase 8

1. **Public Evaluation Endpoint Risk (`POST /api/eval/actors`):** Added strict feature flag (`EVAL_ENABLED=false` default), pre-validation `404` gate in `EvalController`, actor count caps (`500` riders / `100` restaurants / `1000` customers), isolated `@eval.tomatolive.internal` namespace, ephemeral CSPRNG BCrypt password hashing (plaintext discarded immediately), and prominent startup `WARN` log when enabled.
2. **Python Bytecode Hygiene:** Added `__pycache__/` and `*.py[cod]` to `.gitignore`.
3. **Cross-Platform Raw-Body Signer:** Added `tools/simulator/sign_webhook.py` so webhook signing works identically on Windows, Linux, and macOS without relying on Bash/OpenSSL quoting quirks.

---

## 4. Remaining Accepted / Deferred Risks

1. **No Explicit CORS Configuration:** `SecurityConfig` omits `.cors(...)`, enforcing a safe same-origin default. If a browser SPA is deployed on a separate origin, add an explicit environment-driven allowlist (never `*` with credentials).
2. **Rate Limiting Scope:** Only `POST /api/support/ask` enforces application-level rate limiting (`SupportRateLimiter`, in-memory `30 req/min/user`). Place gateway/WAF rate limits in front of `/api/auth/login`, `/api/auth/register`, `/api/orders`, `/api/payments/webhook`, and (if enabled) `/api/eval/actors`.
3. **Provisional Client-Supplied Order Pricing:** Per Phase 2 design, menu catalogue lookup is out of scope; `unit_price` must be verified against a trusted server-side catalogue before accepting real money.
4. **Single Active Webhook Secret:** Zero-downtime dual-secret HMAC rotation is not yet implemented.
5. **Single-Instance In-Memory Components:** `InMemoryTrackingRouter` (SSE) and `SupportRateLimiter` are scoped to one JVM replica. Multi-replica deployments require Redis Pub/Sub and Redis-backed counters.
6. **External Eval Flag Discipline:** Keep `EVAL_ENABLED=false` in all non-evaluation environments; never expose `POST /api/eval/actors` publicly in production.
7. **Redis Auth in Local Dev:** `docker-compose.yml` does not enforce a Redis password by default; configure `REDIS_PASSWORD` and `--requirepass` / private VPC networking in production.
