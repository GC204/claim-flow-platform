# claim-flow-platform

Event-driven claim intake, rules and payment, with an operations console.

Milestone 1 boots the platform only. There is no claim API yet.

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

## Tests

The connectivity test starts Postgres, Kafka, and Redis with Testcontainers and checks that each app can open its database and reach the broker.

```bash
./mvnw verify
```

GitHub Actions runs the same command on every push and pull request. Later milestones add their tests to `.github/workflows/ci.yml`.

## Swagger

Each service exposes its OpenAPI UI and API document:

- claim-intake: http://localhost:8081/swagger-ui/index.html
- claim-adjudication: http://localhost:8082/swagger-ui/index.html
- claim-payment: http://localhost:8083/swagger-ui/index.html
