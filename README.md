# claim-flow-platform

Event-driven claim intake, adjudication, and payment, with an operations console.
Milestones 1-3 are implemented; payment processing and the operations console remain future milestones.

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
decision into `claim_view`.

The adjudication operations API lists and replays received dead letters:

- `GET http://localhost:8082/ops/dead-letters`
- `POST http://localhost:8082/ops/dead-letters/{id}/replay`

## Tests

`verify` runs the service connectivity tests and the intake and adjudication integration tests
with Testcontainers.

```bash
./mvnw -B verify
```

GitHub Actions runs the same command on every push and pull request.

## Swagger

Each service exposes its OpenAPI UI and API document:

- claim-intake: http://localhost:8081/swagger-ui/index.html
- claim-adjudication: http://localhost:8082/swagger-ui/index.html
- claim-payment: http://localhost:8083/swagger-ui/index.html
