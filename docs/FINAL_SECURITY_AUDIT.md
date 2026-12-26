# Tomato Live — Final Security Audit (`docs/FINAL_SECURITY_AUDIT.md`)

**Audit Date:** 2026-12-26 (`main`, Phase 12)  
**Verdict:** **PASS WITH MINOR DOCUMENTED LIMITATIONS**

---

## 1. Control-by-Control Audit

| Area | Implementation Evidence | Status | Notes / Residual Risk |
|---|---|---|---|
| **JWT authentication & expiry** | `JwtService` (JJWT `0.12.7`, HS256, `>= 32-byte` secret), `JwtAuthenticationFilter` | **PASS** | Validates signature, `iss=tomato-live`, `exp`, required claims, live DB `active` flag, and matching role/email on every request. |
| **Role-based authorization** | `SecurityConfig`, `@EnableMethodSecurity`, `@PreAuthorize` | **PASS** | Public signup rejects `ADMIN` (`403`); ownership checks enforce non-disclosing `404` for non-owning customers/restaurants and `403` for rider spoofing or unassigned riders. |
| **Password & token handling** | `BCryptPasswordEncoder`, `UserResponse` omits `passwordHash`, `EvalActorService` hashes an ephemeral CSPRNG secret and discards plaintext | **PASS** | Zero plaintext passwords or JWTs stored, returned unexpectedly, or logged. |
| **HMAC webhook verification** | `PaymentWebhookController` (`byte[] rawBody`), `WebhookSignatureService` (`HmacSHA256`, `MessageDigest.isEqual`) | **PASS** | Constant-time comparison against exact received bytes before JSON parsing. Single active secret (no dual-secret rotation yet). |
| **Replay & timestamp tolerance** | `WebhookSignatureService.validateTimestampFreshness` (`±300s` default) | **PASS** | Freshness runs **before** idempotency lookup — expired replayed events always return `401`. |
| **Event ID & payload hash idempotency** | `PaymentWebhookService`, `WebhookProcessingTxService`, `V3` unique constraints (`uq_payment_webhook_events_provider_event_id`, `uq_payments_order_succeeded`) | **PASS** | Identical retry -> `200 duplicate:true` (zero mutation); modified payload with same ID -> `409 WEBHOOK_PAYLOAD_CONFLICT`; second event on paid order -> `409 PAYMENT_CONFLICT`. |
| **SQL injection protection** | Spring Data JPA derived/parameterized JPQL & bound native queries (`:id`, `:now`, `:batchLimit`) | **PASS** | Zero string-concatenated SQL across `src/main/`. |
| **Input validation** | Jakarta Bean Validation, `OrderPricingService` (`BigDecimal`), finite lat/lng checks, `EvalController` bounds | **PASS** | Rejects NaN/Infinity, out-of-range coordinates, invalid phone/password/email, excess eval counts. |
| **CORS configuration** | No `.cors(...)` configured in `SecurityConfig` | **PASS (same-origin default)** | Safe default (no wildcard `*` with credentials). Separate-origin browser SPAs require adding an explicit allowlist. |
| **Rate limiting** | `SupportRateLimiter` (`30 req/min/user`, selective expired-window pruning fixed in Phase 9) | **Partial** | Protects `/api/support/ask` in-memory per instance. Auth, order, webhook, and eval endpoints rely on gateway/WAF rate limiting in production. |
| **AI prompt-injection & grounding** | `SupportPromptSanitizer`, `SupportGroundingGuard` (regex), read-only service-backed tools | **PASS** | Auth runs before tools; embedded order IDs ignored; suspected injection skips outbound LLM call; regex guard rejects status/ETA/rider hallucinations and secret leak patterns. |
| **Secret exposure in repo, logs & reports** | `.gitignore` excludes `.env*` (`!.env.example`); `StartupSecretsValidator` blocks placeholders in `prod` | **PASS** | Verified in Phase 10/11/12: zero tracked `.env`, `0` secret hits in `docker compose logs app` and `reports/*`. Only `SupportGroundingGuard.java:22` regex literal contains `whsec_`. |
| **Docker hardening** | `Dockerfile` multi-stage build, `eclipse-temurin:21-jre-alpine`, non-root `tomato` user | **PASS** | Zero secrets baked into image layers; logs go to stdout. Local Compose Redis runs without password by default (enable `REDIS_PASSWORD` / `--requirepass` + private network in production). |

---

## 2. Dependency Vulnerability Check Status

Inspected compile dependency tree (`target/dependency-tree.txt` from Phase 8; `pom.xml` unchanged since):
- `spring-boot-starter-parent:3.5.7`, `spring-security-*:6.5.6`, `tomcat-embed-core:10.1.48`, `spring-webmvc:6.2.12`, `hibernate-core:6.6.33.Final`, `flyway-core:11.7.2`, `jjwt-api:0.12.7`, `jackson-*:2.19.2`, `lettuce-core:6.6.0.RELEASE` (transitive `redis-authx-core:0.1.1-beta2`), `springdoc-openapi-starter-webmvc-ui:2.8.13` (`swagger-ui:5.28.1`), `logback-classic:1.5.20`.

**Honest Scanner Limitation:** No automated CVE database scanner (`OWASP Dependency-Check`, `Trivy`, or `Snyk`) is installed in this environment, so **no CVE database scan was executed**. Integrate Trivy/Dependency-Check into CI before public production exposure.

---

## 3. Accepted / Deferred Security Risks

1. **No public cloud WAF / gateway rate limits** on `/api/auth/*`, `/api/orders`, `/api/payments/webhook`, `/api/eval/actors`.
2. **Keep `EVAL_ENABLED=false`** in all non-evaluation deployments.
3. **Provisional client-supplied `unit_price`** until trusted restaurant menu catalogue integration is added.
4. **Single active `PAYMENT_WEBHOOK_SECRET`** (no dual-secret rotation window).
5. **Single-instance in-memory `SupportRateLimiter` & `InMemoryTrackingRouter`.**
6. **No explicit CORS allowlist** (same-origin default only).
