# claim-flow-platform

Event-driven claim intake, adjudication, and payment, with an operations console.
Milestones 1-4 are implemented; the Angular operations console remains a future milestone.

## Boot

From the repository root:

```bash
docker compose up --build
```

Postgres listens on `localhost:5432` (databases `intake`, `adjudication`, and `payment`). Kafka is KRaft, with `localhost:9092` for clients on the host and `kafka:19092` for the apps. Redis listens on `localhost:6379`.

## Health

Each app exposes Spring Boot health, including the database, the broker, and Redis:

- claim-intake: http://localhost:8081/actuator/health
- claim-adjudication: http://localhost:8082/actuator/health
- claim-payment: http://localhost:8083/actuator/health

A ready app returns `"status": "UP"`.

## Claim processing

`POST /claims` accepts a claim submission with an `Idempotency-Key`. Intake stores the claim and
publishes `claim.received` through its transactional outbox. Adjudication applies the seeded
synthetic policies and publishes either `claim.approved` or `claim.denied`. Intake projects that
decision into `claim_view`. Approved claims are reserved as `PENDING`, posted to a synthetic ledger
with the unique reference `pay-{claimId}`, and completed with a `payment.completed` outbox event.
Intake projects payment completion into the same claim view; denied claims do not create payments.

Adjudication and payment each expose dead-letter list and replay APIs:

- `GET http://localhost:8082/ops/dead-letters`
- `POST http://localhost:8082/ops/dead-letters/{id}/replay`
- `GET http://localhost:8083/ops/dead-letters`
- `POST http://localhost:8083/ops/dead-letters/{id}/replay`

Stale pending payments can be resumed with `POST http://localhost:8083/ops/payments/recover-stale`.
The one-shot failure after the ledger commit is disabled by default; set
`CLAIMFLOW_PAYMENT_DEMO_FAULT_ENABLED=true` when starting the payment service to enable it.

## Tests

`verify` runs the service connectivity tests and the intake, adjudication, and payment integration
tests with Testcontainers.

```bash
./mvnw -B verify
```

GitHub Actions runs the same command on every push and pull request.

## Swagger

Each service exposes its OpenAPI UI and API document:

- claim-intake: http://localhost:8081/swagger-ui/index.html
- claim-adjudication: http://localhost:8082/swagger-ui/index.html
- claim-payment: http://localhost:8083/swagger-ui/index.html
