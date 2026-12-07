# HookGuard Production Deployment & Security Guide

This document describes the vendor-neutral production architecture, reverse-proxy rules, egress controls, secret management, and runtime configuration for the initial **single-instance** release of HookGuard.

---

## 1. Required Topology (Single-Instance Initial Release)

- **Single Backend Instance:** Run exactly **1** Spring Boot backend replica for the initial release.
  - Reason: HTTP sessions (`HttpSessionSecurityContextRepository`) and rate-limit buckets (`InMemoryRateLimiterService`) are JVM-local, and `WebhookRetryScheduler` stale-processing recovery does not yet use a distributed lock.
  - Before scaling to `2+` instances, add: (1) shared session store (Spring Session Redis or JDBC), (2) shared rate limiter (e.g. Redis Bucket4j), and (3) scheduler coordination (ShedLock or PostgreSQL `FOR UPDATE SKIP LOCKED`).
- **Same-Origin HTTPS Reverse Proxy (Mandatory for `SameSite=Lax`):**
  - Terminate TLS 1.2+ at your reverse proxy / load balancer and route both the static React SPA (`/*`) and the Spring Boot backend (`/api/*`) under the **exact same origin** (`https://<your-domain>`).
  - Keeping frontend and `/api/*` same-origin ensures `JSESSIONID` (`HttpOnly`, `Secure`, `SameSite=Lax`) and `XSRF-TOKEN` (`Secure`, `SameSite=Lax`) cookies work reliably across all browsers without downgrading to `SameSite=None`.
  - Leave `VITE_API_BASE_URL` unset (empty) when building the frontend (`npm run build`) so requests use relative `/api/...` paths on the same origin.

---

## 2. Reverse-Proxy Configuration Requirements

Platform-specific syntax varies (Nginx, Caddy, Envoy, cloud ALB/CDN), so adapt these mandatory directives to your chosen proxy:

1. **Request Body Size Limit (Defense-in-Depth with `BoundedWebhookBodyFilter`):**
   - Enforce a hard proxy body limit of `1m` (`1,048,576` bytes) on `/api/webhooks/` (and appropriate modest caps on auth/API routes, e.g., `64k`).
   - Example (Nginx): `client_max_body_size 1m;`
2. **Edge Rate Limiting (Second Layer Above App Limiter):**
   - Rate-limit by client IP at the proxy/WAF for:
     - `POST /api/auth/login`
     - `POST /api/auth/register`
     - `GET /api/auth/csrf`
     - `POST /api/organizations/invitations/accept`
     - `POST /api/webhooks/`
3. **Trusted Forwarded Headers:**
   - Ensure the reverse proxy overwrites/sets `X-Forwarded-For` and `X-Forwarded-Proto: https` (do not blindly append untrusted client-supplied `X-Forwarded-*` headers).
   - `server.tomcat.remoteip.internal-proxies` defaults strictly to loopback (`127\.0\.0\.1|::1|0:0:0:0:0:0:0:1`). If your reverse proxy runs on a different host/subnet, set `HOOKGUARD_TRUSTED_PROXY_IPS` to the exact regex of your trusted proxy IPs (`server.forward-headers-strategy=native` ignores `X-Forwarded-*` from untrusted IPs).
4. **Security Response Headers on Frontend HTML/Assets & API:**
   - Spring Security emits CSP, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin`, and HSTS (only on HTTPS requests, including proxied `X-Forwarded-Proto: https` from explicitly trusted proxies).
   - `Strict-Transport-Security` omits `includeSubDomains` by default (`HOOKGUARD_HSTS_INCLUDE_SUBDOMAINS=false`). Enable `HOOKGUARD_HSTS_INCLUDE_SUBDOMAINS=true` **only** if HookGuard's domain and every subdomain enforce HTTPS domain-wide.
   - Also configure your reverse proxy / static file server to emit matching headers on static SPA routes (`/` and `/assets/*`):
     - `Strict-Transport-Security: max-age=31536000` (add `; includeSubDomains` only if all subdomains enforce HTTPS)
     - `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'; form-action 'self'`
     - `X-Content-Type-Options: nosniff`
     - `X-Frame-Options: DENY`
     - `Referrer-Policy: strict-origin-when-cross-origin`

---

## 3. Outbound Egress Firewall (Mandatory SSRF Defense-in-Depth)

HookGuard's `RestClientConfig` + `DestinationUrlValidator` disables persistent keep-alive connection reuse on webhook deliveries and binds Apache HttpClient 5's `DnsResolver` directly to `resolveAndValidate(host)` so fresh DNS resolution and special-IP blocking occur right before every TCP socket dial (closing the application-level DNS-rebinding TOCTOU window while preserving original hostnames for SNI and TLS certificate/hostname verification), with redirects disabled and connect/socket/total delivery deadlines enforced.

> **Important Limitation:** Application-layer DNS validation inside the JVM cannot inspect OS `/etc/hosts` overrides outside DNS, compromised upstream resolvers, or downstream NAT/BGP routing where a public-looking IP routes into internal infrastructure. Therefore, DNS pinning in the HTTP client does **not** eliminate SSRF alone—host/VPC outbound egress filtering is **mandatory**.

As mandatory defense-in-depth, configure host/VPC outbound firewall rules on the backend runtime to **DENY** outbound TCP traffic (except to your Neon PostgreSQL database port `5432` and DNS) to:
- Loopback (`127.0.0.0/8`, `::1/128`)
- RFC 1918 private networks (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`)
- Link-local & cloud metadata (`169.254.0.0/16`, `fe80::/10`, `fd00:ec2::254`, `100.100.100.200`)
- Carrier-Grade NAT (`100.64.0.0/10`)
- IPv6 Unique Local (`fc00::/7`) and transition/NAT64 ranges (`64:ff9b::/96`, `2002::/16`, `2001::/32`)

*(Optional hardening: route outbound webhook traffic through a dedicated egress proxy such as Smokescreen in a separate isolated network.)*

---

## 4. Environment Variables Reference (Production)

Supply secrets exclusively through your secret manager / platform runtime environment—never commit `.env` files or secrets to source control.

| Variable | Required | Default / Example | Notes |
|---|---|---|---|
| `HOOKGUARD_DB_URL` | **Yes** | `jdbc:postgresql://<pooler-host>/<db>?sslmode=verify-full` | Pooled Neon runtime JDBC URL |
| `HOOKGUARD_DB_USERNAME` | **Yes** | *(secret)* | Runtime DB username |
| `HOOKGUARD_DB_PASSWORD` | **Yes** | *(secret)* | Runtime DB password |
| `HOOKGUARD_DB_SSLMODE` | No | `verify-full` | Set `require` only if CA verification cannot be used *(depends on host CA store)* |
| `HOOKGUARD_CORS_ALLOWED_ORIGINS` | **Yes** | `https://<your-domain>` | Exact origin(s), comma-separated, **no wildcards** |
| `HOOKGUARD_COOKIE_SECURE` | No | `true` | Must remain `true` in production HTTPS |
| `HOOKGUARD_SECRET_ENCRYPTION_KEY` | **Yes** | *(32-byte Base64 AES-256 key)* | Generate via `openssl rand -base64 32` |
| `HOOKGUARD_SECRET_ENCRYPTION_KEY_VERSION` | No | `v1` | Current encryption key version ID |
| `HOOKGUARD_SECRET_ENCRYPTION_PREVIOUS_KEYS` | No | *(empty)* or `v1:<b64>,v0:<b64>` | Retained keys for decrypting older secrets during key rotation |
| `HOOKGUARD_SECRET_ALLOW_PLAINTEXT_READ` | No | `true` | Keep `true` during Stage A & Stage B migration window; set `false` immediately after Stage B verifies `unencrypted_count = 0` |
| `HOOKGUARD_SECRET_MIGRATE_PLAINTEXT_ON_STARTUP` | No | `false` | Set `true` only during isolated Stage B migration pass (never combined with Stage A DDL rollout), then reset to `false` |
| `HOOKGUARD_WEBHOOK_ALLOW_LEGACY_V0` | No | `true` | Set `false` once all senders upgrade to `t=<epoch>,v1=<hex>` |
| `HOOKGUARD_WEBHOOK_REPLAY_WINDOW_SECONDS` | No | `300` | Max age for `v1` webhook timestamps |
| `HOOKGUARD_WEBHOOK_MAX_FUTURE_SKEW_SECONDS` | No | `60` | Allowed future clock skew for `v1` timestamps |
| `HOOKGUARD_TRUSTED_PROXY_IPS` | Depends on host | `127\\.0\\.0\\.1\|::1\|0:0:0:0:0:0:0:1` | Regex of explicitly trusted reverse-proxy IPs (`server.tomcat.remoteip.internal-proxies`); defaults to loopback only |
| `HOOKGUARD_FORWARD_HEADERS_STRATEGY` | No | `native` | Uses Tomcat `RemoteIpValve` |
| `HOOKGUARD_HSTS_INCLUDE_SUBDOMAINS` | No | `false` | Set `true` only when the domain and all subdomains enforce HTTPS |
| `HOOKGUARD_SESSION_TIMEOUT` | No | `30m` | Explicit HTTP session idle timeout |
| `HOOKGUARD_DEFAULT_ORG_OWNER_EMAIL` | No | *(empty)* | Set once if bootstrapping ownership on legacy `Default Organization` |
| `HOOKGUARD_SCHEDULER_ENABLED` | No | `true` | Set `false` during maintenance/migration rehearsals |
| `HOOKGUARD_SCHEDULER_WORKER_THREADS` | No | `4` | Concurrent delivery worker threads |
| `HOOKGUARD_INVITATION_EXPIRATION_HOURS` | No | `168` | Default 7-day invitation lifetime |
| `HOOKGUARD_INVITATION_CREATION_ENABLED` | No | `true` | Set `false` to disable creating new invitations until email delivery is integrated |
| `HOOKGUARD_RATE_LIMIT_*` | No | Built-in defaults | Override `hookguard.rate-limit.*` thresholds if needed |

---

## 5. Webhook Signature Protocol Migration (`v0` -> `v1`)

- **Legacy `v0` format (deprecated, enabled by default during migration):**
  - Header: `X-HookGuard-Signature: sha256=<64-hex-hmac>`
  - Signed input: raw HTTP body bytes only.
- **Versioned `v1` replay-protected format:**
  - Header: `X-HookGuard-Signature: t=<unixEpochSeconds>,v1=<64-hex-hmac>`
  - Canonical signed input bytes:
    `"v1\n" + <timestamp> + "\n" + <utf8Len(X-Event-Id)> + ":" + <X-Event-Id> + "\n" + <utf8Len(X-Event-Type)> + ":" + <X-Event-Type> + "\n" || <rawPayloadBytes>`
  - Outbound deliveries from HookGuard emit both `X-HookGuard-Signature` (`v0`) and `X-HookGuard-Signature-V1` (`v1`) during the migration window.
  - Once all inbound webhook integrations submit `t=...,v1=...`, set `HOOKGUARD_WEBHOOK_ALLOW_LEGACY_V0=false`.

---

## 6. Controlled Invitations & Email Delivery Limitation

Organization invitations use consent-based single-use SHA-256-hashed tokens (`hginv_...`) with exact normalized email verification, expiration, and pessimistic row locking on acceptance. Because no external transactional email provider is currently bundled, HookGuard does **not** send invitation emails; instead, `POST /api/organizations/invitations` returns the raw `invitationToken` once at creation time for manual/controlled out-of-band sharing and never logs tokens or exposes them on subsequent reads.

- To disable new invitation creation until transactional email delivery is integrated, set `HOOKGUARD_INVITATION_CREATION_ENABLED=false` (existing pending invitations can still be viewed, accepted, declined, or revoked).
- Before opening broad self-serve onboarding to untrusted tenants, integrate your transactional email provider (SMTP/SES/Postmark) to deliver the invitation acceptance link/token directly to `invitedEmail` rather than returning the raw token in the HTTP response.

---

## 7. Health, Readiness, Logging, Backups & Monitoring

### Health & Readiness Check
- Expose `GET /api/health` publicly (returns HTTP `200` with minimal JSON `{"service":"HookGuard","status":"UP","timestamp":"..."}`, leaking zero database/environment internals) for reverse-proxy liveness/readiness probes.
- Require startup probes to confirm the JVM finishes Flyway (`V1`–`V5`) and Hibernate `ddl-auto=validate` before routing production traffic.

### Production Logging (No Sensitive Data)
- `application.properties` configures `logging.level.root=INFO`, `logging.level.com.hookguard=INFO`, `logging.level.org.springframework.security=WARN`, `logging.level.org.hibernate.SQL=WARN`, and `server.error.include-*=never`.
- Application code never logs passwords, JDBC URLs/credentials, AES master keys, webhook signing secrets, raw invitation tokens, or session/CSRF cookies. Configure log retention/scrubbing at the hosting/log-aggregator layer as defense-in-depth.

### Backups & Recovery
- Maintain automated Neon point-in-time / branch snapshots before every schema migration or key change (see [DATABASE_MIGRATION_RUNBOOK.md](./DATABASE_MIGRATION_RUNBOOK.md)).
- Store `HOOKGUARD_SECRET_ENCRYPTION_KEY` (and any `HOOKGUARD_SECRET_ENCRYPTION_PREVIOUS_KEYS`) in a durable external secret manager with backup copies; losing the master key makes encrypted secrets unrecoverable without rotating every endpoint secret.

### Required Production Telemetry & Alerts
Monitor both HTTP proxy/application logs and PostgreSQL delivery tables:
- **HTTP edge & backend responses:** Alert on spikes in `401` (bad signatures or auth failures), `403` (authorization/CSRF denials), `429` (rate-limiter triggers / brute-force / flood), and `5xx` (server/DB errors).
- **Webhook delivery health:** Track failed `delivery_attempts` (`success = FALSE`), `RETRYING` backlog depth (`status = 'RETRYING'`), stuck `PROCESSING` rows (`processing_started_at`), and `DEAD_LETTER` event growth (`status = 'DEAD_LETTER'`) via `/api/dashboard/stats` (per org) or read-only operational queries.

---

## 8. Application Controls vs. Hosting-Provider / Infrastructure Responsibilities

| Security / Operational Control | Handled by HookGuard Application | Required at Hosting / Infrastructure / Operator Layer |
|---|---|---|
| **TLS & Same-Origin Routing** | Enforces HTTPS-only cookies (`HOOKGUARD_COOKIE_SECURE=true`) & HSTS when request is HTTPS | TLS 1.2+ termination, valid certificates, and serving SPA + `/api/*` under one `https://<domain>` origin |
| **Forwarded Headers** | Tomcat `RemoteIpValve` trusts only `HOOKGUARD_TRUSTED_PROXY_IPS` (loopback default) | Strip/overwrite untrusted client `X-Forwarded-For` & `X-Forwarded-Proto`; configure exact proxy IP regex |
| **CSRF, Session & Security Headers** | SameSite=Lax cookies, `XSRF-TOKEN` SPA handler, `30m` session timeout, CSP/HSTS/XFO/nosniff/Referrer-Policy on `/api/*` | Emit matching HSTS/CSP/XFO/nosniff/Referrer-Policy headers on static SPA assets (`/`, `/assets/*`) |
| **Ingress Size & Rate Limits** | `BoundedWebhookBodyFilter` (1 MB cap), `RateLimitFilter` + progressive login throttling (`429` + `Retry-After`) | Edge/WAF 1 MB body cap on `/api/webhooks/` and edge IP rate limits before traffic reaches JVM |
| **SSRF Protection** | `DestinationUrlValidator` + HttpClient 5 per-delivery DNS resolver, redirects off, timeouts/deadlines | **Mandatory** host/VPC outbound egress firewall blocking private, loopback, link-local/metadata, CGNAT, and IPv6 ULA/transition ranges |
| **Data & Secret Encryption** | AES-256-GCM at rest (`SecretEncryptionService`), Bcrypt, SHA-256 invitation tokens, strict CORS allowlist | Neon `sslmode=verify-full` connectivity, external secret manager, DB backups, and CI dependency scanning (`npm audit --omit=dev`, `mvn org.owasp:dependency-check-maven:check`; Java 21 required for both `java` and `mvn`, no `mvnw` wrapper) |
| **Single-Instance Correctness** | Bounded JVM rate limiter, HTTP session store, atomic DB event claiming | Run strictly **1** backend replica until external session/rate-limit/scheduler locks are introduced |
