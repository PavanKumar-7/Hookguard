# HookGuard — Multi-Tenant Webhook Delivery Platform

HookGuard is a multi-tenant webhook delivery platform built with Java 21, Spring Boot, React, and PostgreSQL. It enables organizations to register webhook endpoints, ingest signed events, securely deliver payloads to external destination URLs, and track delivery attempts with automated retries.

The project focuses on core backend engineering concepts including multi-tenancy, session-based authentication and RBAC, asynchronous scheduled processing, webhook security, schema migrations, and fault-tolerant delivery.

---

## Features

### Authentication and Multi-Tenancy
- User registration, login, and logout.
- Secure password hashing with BCrypt (enforcing the 72 UTF-8 byte limit on both registration and login).
- Session-based authentication using Spring Security.
- Organization creation, invitations, and membership management.
- Role-based access control with `OWNER`, `ADMIN`, and `MEMBER` roles.
- Organization-level tenant data isolation.

### Webhook Management
- Create, activate, deactivate, rotate secrets, and delete webhook endpoints.
- Receive webhook events through a dedicated ingestion API (`POST /api/webhooks/{endpointId}/events`).
- Verify incoming webhook signatures using HMAC-SHA256 (`t=<epochSeconds>,v1=<hex>`, with configurable legacy `sha256=<hex>` compatibility).
- Detect duplicate event IDs and reject conflicting payloads.

### Reliable Event Delivery
- Asynchronous scheduled webhook delivery.
- Automatic retries with exponential backoff.
- Maximum of 4 automatic delivery attempts.
- Dead-letter handling (`DEAD_LETTER`) for permanently failed events.
- Manual retry support for dead-letter events.
- Delivery history and attempt-level tracking.

### Security
- HMAC-SHA256 signature verification.
- Timestamp-based replay protection (300-second replay window and 60-second future-skew allowance by default).
- AES-256-GCM encryption for webhook signing secrets at rest.
- CSRF protection (`X-XSRF-TOKEN`) and organization membership validation.
- SSRF defenses, including dial-time DNS revalidation, private/loopback target blocking, and disabled redirects.
- Request payload size limits (1 MB), rate limiting, and bounded response reading (4 KB summary).
- Sanitized error responses without stack trace or exception leakage.

---

## Technology Stack

| Layer | Technologies |
|---|---|
| Backend | Java 21, Spring Boot 3.4.13 |
| Security | Spring Security 6.5, BCrypt, HMAC-SHA256, AES-256-GCM |
| Frontend | React 19, TypeScript, Vite |
| Database | PostgreSQL (H2 in-memory for tests) |
| Database Migrations | Flyway |
| Build Tool | Maven |
| Testing | JUnit 5, Spring Boot Test |
| Frontend Quality | TypeScript, Oxlint |

---

## Architecture

```text
React Frontend (React + Vite)
             |
             | REST API (/api/*)
             v
    Spring Boot Backend
+-------------------------+
| Security & RBAC         |
| Event Ingestion Service |
| Endpoint Management     |
| Delivery & Retry Engine |
+-------------------------+
    |         |          |
    v         v          v
PostgreSQL  Retry     External
            Scheduler Webhook URLs
```

The backend handles authentication, tenant authorization, event ingestion, signature verification, delivery scheduling, retry processing, and delivery history. PostgreSQL stores users, organizations, memberships, invitations, webhook endpoints, events, and delivery attempts.

---

## Webhook API

### Ingest an Event

```http
POST /api/webhooks/{endpointId}/events
Content-Type: application/json
X-Event-Id: event-123
X-Event-Type: order.created
X-HookGuard-Signature: t=<epoch-seconds>,v1=<hmac-sha256-hex>
```

The incoming signature is verified against the exact raw request body using the endpoint's decrypted signing secret.

### Idempotency Behavior

| Scenario | Response |
|---|---|
| New valid event | `202 Accepted` |
| Duplicate event with identical event type and payload | `200 OK` |
| Same event ID with conflicting event type or payload | `409 Conflict` |

---

## Retry Strategy

Failed webhook deliveries are retried automatically using exponential backoff:

- Initial retry delay: `10` seconds
- Subsequent retry delays: `20` seconds and `40` seconds (capped at `3600` seconds by default)
- Maximum automatic attempts: `4`
- Events that exhaust automatic attempts are transitioned to `DEAD_LETTER`
- Dead-letter events can be triggered once via manual retry

---

## Local Development

### Prerequisites
- Java 21
- Maven
- Node.js and npm
- PostgreSQL database

### 1. Clone the Repository

```bash
git clone https://github.com/PavanKumar-7/Hookguard.git
cd Hookguard
```

### 2. Configure the Backend

Set the required environment variables expected by `src/main/resources/application.properties` before starting the backend:

- `HOOKGUARD_DB_URL` — PostgreSQL JDBC URL (for example with `sslmode=require` or `verify-full`)
- `HOOKGUARD_DB_USERNAME` — PostgreSQL username
- `HOOKGUARD_DB_PASSWORD` — PostgreSQL password
- `HOOKGUARD_CORS_ALLOWED_ORIGINS` — Allowed frontend origin (for example `http://localhost:5173`)
- `HOOKGUARD_SECRET_ENCRYPTION_KEY` — 32-byte Base64-encoded AES-256-GCM master key

Do not commit database passwords, encryption keys, signing secrets, or other credentials.

### 3. Run the Backend

From the project root:

```bash
mvn spring-boot:run
```

Flyway manages database schema migrations (`V1`–`V5`) automatically during startup.

### 4. Run the Frontend

Open another terminal:

```bash
cd frontend
npm install
npm run dev
```

Use the local frontend URL printed by Vite (by default `http://localhost:5173`; `/api` requests are proxied to `http://localhost:8080`). Ensure the backend and PostgreSQL database are configured and running.

---

## Testing and Build Verification

The repository has been verified with:

- **239** backend automated tests passing, with zero failures, zero errors, and zero skipped tests.
- Frontend TypeScript check and Vite production build completed cleanly.
- Frontend lint (`oxlint`) completed with zero errors and one pre-existing warning.

Backend test command:

```bash
mvn test
```

Frontend production build:

```bash
cd frontend
npm run build
```

Frontend lint:

```bash
cd frontend
npm run lint
```

---

## Key Engineering Concepts Demonstrated

- Designing REST APIs with Spring Boot
- Session authentication and role-based authorization using Spring Security
- Multi-tenant data isolation
- Secure webhook signature generation and verification (HMAC-SHA256)
- Idempotent event ingestion
- Asynchronous processing and scheduled retry jobs
- Exponential backoff retry strategies and dead-letter handling
- Database schema versioning with Flyway
- Encryption of sensitive secrets at rest (AES-256-GCM)
- Backend integration and security testing

---

## Project Status

HookGuard is a locally developed portfolio project. Backend and frontend build and test verification have been completed, and the application is **not currently deployed** as a publicly hosted service.

---

## Repository & Documentation

- [GitHub — PavanKumar-7/Hookguard](https://github.com/PavanKumar-7/Hookguard)
- Additional operational and security documentation is available in [`docs/`](docs/):
  - [`docs/DATABASE_MIGRATION_RUNBOOK.md`](docs/DATABASE_MIGRATION_RUNBOOK.md)
  - [`docs/PRODUCTION_DEPLOYMENT_AND_SECURITY.md`](docs/PRODUCTION_DEPLOYMENT_AND_SECURITY.md)
