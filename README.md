# ClaimFlow Platform

ClaimFlow is a local, event-driven insurance-claim processing demonstration. It uses synthetic
data to show claim intake, rules-based adjudication, and payment processing with an at-least-once
delivery model and database-enforced duplicate-payment protection.

The Angular operations console is served at <http://localhost:4200>. The backend consists of three
independently runnable Spring Boot services. This repository is a development/demo system, not a
production claims or payment platform.

## Prerequisites

- Docker Desktop (or Docker Engine) with the Docker Compose v2 plugin, running.
- Java 21 for building or testing the backend outside containers. Maven is provided by `mvnw` /
  `mvnw.cmd`.
- Node.js 24 and npm for running or testing the Angular console outside containers.
- Internet access on first build so Docker and package managers can retrieve dependencies.

You do not need a host Java or Node installation to run the full application with Docker Compose.

## Run the application

From the repository root:

```shell
docker compose up --build -d
docker compose ps
```

Wait for the three Spring services to report healthy, then open
<http://localhost:4200>. To follow service logs, use `docker compose logs -f claim-intake`
(replace the service name as needed). To stop the stack, run `docker compose down`.

To discard the local synthetic database state and start fresh, remove Compose volumes before
starting the stack again:

```shell
docker compose down -v
docker compose up --build -d
```

This removes local container data; do not use it if you need to keep the current demo state.

The local Compose stack publishes:

| Component | Host address | Local credentials / notes |
|---|---|---|
| Operations console | <http://localhost:4200> | Angular app served by Nginx |
| Claim intake | <http://localhost:8081> | HTTP API, Swagger UI, health |
| Claim adjudication | <http://localhost:8082> | HTTP operations API, Swagger UI, health |
| Claim payment | <http://localhost:8083> | HTTP operations API, Swagger UI, health |
| PostgreSQL | `localhost:5432` | User/password `claimflow`; databases `intake`, `adjudication`, `payment` |
| Kafka | `localhost:9092` | Host clients; Compose services use `kafka:19092` |
| Redis | `localhost:6379` | Timeline cache |

Compose uses development-only database credentials and publishes unauthenticated HTTP and
infrastructure ports. Do not expose this setup to an untrusted network or use real personal,
insurance, or payment data.

### Optional: run the console with the Angular dev server

Start the backend and dependencies with Compose, then stop the containerized console to free
port 4200:

```powershell
docker compose up --build -d
docker compose stop claim-console
Set-Location claim-console
npm ci
npm start
```

Open <http://localhost:4200>. The Angular dev-server proxy sends API requests to the Compose-
published backend ports. Run `docker compose start claim-console` to use the containerized console
again.

### Optional: demonstrate the payment retry

The one-shot demo fault fires after the synthetic ledger commit and is disabled by default. Enable
it in the shell that starts Compose:

```powershell
$env:CLAIMFLOW_PAYMENT_DEMO_FAULT_ENABLED = "true"
docker compose up --build -d claim-payment claim-console
```

In the console, use **Arm next approval** before submitting an approved claim. The first attempt
fails after posting to the ledger; the retry safely completes the payment. The fault is in-memory
and one-shot. It does not replace the automated failure tests.

## High-level design (HLD)

### Components and boundaries

| Component | Owns | Storage / responsibility |
|---|---|---|
| `claim-intake` | Claim submissions, idempotency, and the console read model | PostgreSQL `intake`; publishes `claim.received`; projects decisions and completed payments into `claim_view` |
| `claim-adjudication` | Synthetic policy catalog and one decision per claim | PostgreSQL `adjudication`; consumes `claim.received`; publishes `claim.approved` or `claim.denied` |
| `claim-payment` | Payment lifecycle and synthetic ledger | PostgreSQL `payment`; consumes `claim.approved`; publishes `payment.completed` |
| `claim-console` | Browser user interface and same-origin API proxy | Angular static app served by Nginx; no business database and no Kafka access |
| Kafka | Durable asynchronous service-to-service transport | Single-broker KRaft setup for local development |
| Redis | Best-effort cache for terminal claim timelines | Cache only; it is not part of payment processing or the payment guarantee |

Each backend service owns its database and changes its own business data. Backend services
communicate through Kafka rather than reading or writing another service's database. The console
uses HTTP APIs; Nginx proxies `/api/intake/`, `/api/adjudication/`, and `/api/payment/` to the
corresponding service.

```mermaid
flowchart LR
    Browser --> Console["claim-console<br/>Angular + Nginx"]
    Console -->|HTTP /api/intake| Intake["claim-intake"]
    Console -->|HTTP /api/adjudication| Adjudication["claim-adjudication"]
    Console -->|HTTP /api/payment| Payment["claim-payment"]

    Intake --> IntakeDB[("intake DB<br/>claims, outbox, claim_view")]
    Intake -->|claim.received| Kafka[Kafka]
    Kafka --> Adjudication
    Adjudication --> AdjudicationDB[("adjudication DB<br/>policies, decisions, inbox, outbox")]
    Adjudication -->|claim.approved / claim.denied| Kafka
    Kafka --> Payment
    Payment --> PaymentDB[("payment DB<br/>payments, ledger, inbox, outbox")]
    Payment -->|payment.completed| Kafka
    Kafka -->|decision and payment projections| Intake
    Intake --> Redis[(Redis timeline cache)]
```

### Claim lifecycle

1. Intake accepts a claim, persists it with an outbox event, and returns its claim ID.
2. The intake outbox relay publishes `claim.received`. Adjudication evaluates its seeded policy
   and publishes one decision event.
3. Intake consumes the decision to update the claim timeline. Payment consumes approvals only;
   denied claims do not create payments.
4. Payment reserves a `PENDING` payment, posts one ledger entry, then conditionally completes the
   payment and emits `payment.completed`.
5. Intake projects payment completion into the timeline. Terminal timeline responses may be
   cached in Redis for five minutes; pending timelines bypass the cache so asynchronous updates
   remain visible.

## Low-level design (LLD)

### Event contract and delivery

Events use a versioned JSON envelope with `eventId`, `eventType`, `eventVersion`, `occurredAt`,
`claimId`, `correlationId`, and a type-specific `payload`. Kafka records are keyed by claim ID.
Amounts are integer USD cents.

| Topic | Producer | Consumer | Payload purpose |
|---|---|---|---|
| `claim.received` | Intake | Adjudication | Policy number, claimant, incident date, claimed amount, description |
| `claim.approved` | Adjudication | Payment and intake projection | Decision ID, payable amount, rule trace |
| `claim.denied` | Adjudication | Intake projection | Decision ID, reason code, rule trace |
| `payment.completed` | Payment | Intake projection | Payment ID, ledger reference, amount |
| `<source-topic>.dlt` | Owning consumer's error handler | Operations replay | Failed source message and failure metadata |

Each service writes its business change and outbox row in one database transaction. A relay
publishes pending outbox rows and then marks them published; a crash between those operations can
publish a duplicate. Consumers use an inbox key of `(consumer_name, event_id)` in the same
transaction as their business write. Delivery is therefore treated as at-least-once, not exactly
once.

### Duplicate-payment guarantee

The guarantee is enforced by database constraints and an idempotent ledger operation, not by
Kafka or Redis:

1. Intake requires an `Idempotency-Key`. Repeating the same key and body returns the original
   claim; reusing the key with a different body returns HTTP 409.
2. `decisions.claim_id` and `payments.claim_id` are unique, so distinct event IDs cannot create a
   second decision or payment for the same claim.
3. The payment row is reserved as `PENDING` before posting to the ledger. The ledger reference is
   deterministic (`pay-{claimId}`) and unique. Reposting after a crash returns the existing
   ledger entry.
4. Payment completion is conditional on the row still being `PENDING`. Completion, its inbox row,
   and the `payment.completed` outbox row are committed together.
5. A redelivered approval resumes a pending payment or acknowledges a completed one without
   posting another ledger entry. A stale-pending recovery endpoint handles payments left pending
   beyond the configured five-minute threshold.

Transient consumer failures receive bounded retries; poison messages are classified and sent to a
dead-letter topic and persisted in the owning service's `dead_letters` table. Operations can list
and replay persisted dead letters. The payment demo fault exercises the crash window after the
ledger commit. Redis is not involved in any of these guarantees.

### Data model

| Database | Principal tables | Key constraints / purpose |
|---|---|---|
| `intake` | `claims`, `claim_view`, `inbox`, `outbox` | Unique idempotency key; claim view combines received, decision, and payment projection data |
| `adjudication` | `policy_catalog`, `decisions`, `inbox`, `outbox`, `dead_letters` | One decision per claim; policy term/status, coverage limit, and deductible |
| `payment` | `payments`, `ledger_entries`, `inbox`, `outbox`, `dead_letters` | One payment per claim; one ledger entry per payment; unique ledger reference |

Flyway migrations create these structures at service startup. The policy catalog is seeded with
synthetic policies `POL-100`, `POL-200`, and `POL-300`. Adjudication applies rules in this order:
policy exists, policy is active and covers the incident date, amount is within coverage, then
claimed amount minus deductible is positive. Denial reason codes are respectively
`POLICY_NOT_FOUND`, `POLICY_LAPSED`, `OVER_LIMIT`, and `BELOW_DEDUCTIBLE`; the rule trace is
included in the claim timeline.

### HTTP API reference

All service URLs below are host-published Compose ports. Each service also has Swagger UI at
`/swagger-ui/index.html` and its OpenAPI document at `/v3/api-docs`.

| Service | Method and path | Purpose |
|---|---|---|
| Intake (`8081`) | `POST /claims` | Submit a claim; requires `Idempotency-Key` (201 new, 200 idempotent replay, 409 key/body conflict) |
| Intake (`8081`) | `GET /claims/{id}` | Get the submitted claim |
| Intake (`8081`) | `GET /claims` | List claims newest first |
| Intake (`8081`) | `GET /claims/{id}/timeline` | Get received, decision/denial, and payment timeline |
| Adjudication (`8082`) | `GET /ops/dead-letters` | List adjudication dead letters and unreplayed count |
| Adjudication (`8082`) | `POST /ops/dead-letters/{id}/replay` | Replay a persisted adjudication dead letter |
| Payment (`8083`) | `GET /ops/dead-letters` | List payment dead letters and unreplayed count |
| Payment (`8083`) | `POST /ops/dead-letters/{id}/replay` | Replay a persisted payment dead letter |
| Payment (`8083`) | `POST /ops/payments/recover-stale` | Resume stale pending payments |
| Payment (`8083`) | `GET /ops/payments/demo-fault` | Read demo-fault state |
| Payment (`8083`) | `POST /ops/payments/demo-fault/arm` | Arm the next one-shot payment failure when enabled |
| All services | `GET /actuator/health` | Read service health |

Example claim submission from PowerShell:

```powershell
$headers = @{ "Idempotency-Key" = "demo-claim-001" }
$claim = @{
    policyNumber = "POL-100"
    claimantName = "Synthetic Claimant"
    incidentDate = "2026-12-24"
    claimedAmountCents = 5000
    description = "Synthetic demo claim"
}
Invoke-RestMethod -Uri "http://localhost:8081/claims" -Method Post `
    -Headers $headers -ContentType "application/json" -Body ($claim | ConvertTo-Json)
```

### Health and API documentation

Open the health endpoint and Swagger UI for each service:

| Service | Health | Swagger UI | OpenAPI |
|---|---|---|---|
| Intake | <http://localhost:8081/actuator/health> | <http://localhost:8081/swagger-ui/index.html> | <http://localhost:8081/v3/api-docs> |
| Adjudication | <http://localhost:8082/actuator/health> | <http://localhost:8082/swagger-ui/index.html> | <http://localhost:8082/v3/api-docs> |
| Payment | <http://localhost:8083/actuator/health> | <http://localhost:8083/swagger-ui/index.html> | <http://localhost:8083/v3/api-docs> |

A healthy service reports `"status": "UP"`.

## Tests and CI

The backend integration/connectivity suite uses Testcontainers and therefore requires a working
Docker daemon:

```shell
./mvnw -B verify
```

On Windows PowerShell, use:

```powershell
.\mvnw.cmd -B verify
```

Run the console unit tests and production build with Node 24:

```powershell
Set-Location claim-console
npm ci
npm test
npm run build
```

### End-to-end UI tests (Playwright)

The Angular console includes a Playwright end-to-end test suite at
`claim-console/tests/e2e/`. Tests cover claim submission, claim detail /
timeline, dead-letter queues, and the demo fault panel, each capturing
screenshots, traces, and video.

```powershell
Set-Location claim-console
npm run e2e           # run all E2E tests
npm run e2e:report    # open the HTML report in your browser
```

Test artifacts (screenshots, traces, videos, HTML report) are generated in
`claim-console/test-results/` and `claim-console/tests/e2e/playwright-report/`
and are gitignored.

### Demo video

A recorded walkthrough of submitting a claim through the console:

[![ClaimFlow demo video](docs/claim-submit-demo.webm)](docs/claim-submit-demo.webm)

Click the image to play the video (GitHub renders `.webm` inline).

GitHub Actions runs backend verification and the console install, tests, and production build on
pushes and pull requests.

## Technology and security notes

- Java 21, Spring Boot 3.5, Maven, PostgreSQL 16, Apache Kafka 3.9 in KRaft mode, Redis 7,
  Angular, Nginx, and Docker Compose.
- The console has no authentication and the Compose environment uses development credentials.
  Add authentication, TLS, managed secrets, production-grade broker/database configuration,
  operational monitoring, and an external ledger integration before any production use.
- All claim, policy, and payment data in this project is synthetic.
