# Implementation checklist

Source of truth for claim-flow-platform. Update this file in the same change as the work it tracks.

## How to mark status

| Marker | Status |
| --- | --- |
| `[ ]` | To do |
| `[~]` | In progress |
| `[x]` | Done |

Rules:

- Only one milestone is `IN PROGRESS` at a time.
- Start a milestone only after it is approved, and only after the previous milestone is `DONE`.
- Mark a feature `[~]` when work on it starts, and `[x]` when it is implemented and its tests pass.
- Mark a milestone `DONE` only when every feature and every exit check under it is `[x]`.
- Do not add scope here without calling it out. Out-of-scope work stays out of scope.

## Snapshot

| Milestone | Status |
| --- | --- |
| M1 — Skeleton | Done |
| M2 — Intake | Done |
| M3 — Adjudication | Done |
| M4 — Payment guarantee | Done |
| M5 — Operations console | To do |

## Locked decisions

- [x] Three backend services: `claim-intake`, `claim-adjudication`, `claim-payment`. Angular is the console, not a fourth service.
- [x] One Postgres database per service. Kafka is the only path between services.
- [x] Straight-through rules. No adjuster queue and no manual approval event.
- [x] Console work starts after M4. No Angular app before the payment tests are green.
- [x] Duplicate-payment proof is automated tests plus a one-shot demo fault after the ledger commit and before completion.
- [x] Polling transactional outbox (`FOR UPDATE SKIP LOCKED`). No Debezium.
- [x] Postgres unique keys are the payment guarantee. Redis caches the claim timeline for the console and is not on the payment path.
- [x] Amounts are integer USD cents.
- [x] No login. The console talks to localhost APIs.
- [x] Synthetic data only. No real payment network and no real personal data.
- [x] The console reads list and timeline from an intake `claim_view`. Dead-letter counts stay in the service that owns that consumer.

## Out of scope

- Human adjuster review, thresholds, and assignment queues
- Authentication, authorization, and multi-tenancy
- Debezium or any other CDC connector
- A separate bank service
- A fourth service or a separate query database for the console
- Kafka transactions as the proof that a claim is paid once
- Using Redis as an idempotency lock

## Event and data contract

These names are fixed for later milestones. M1 does not create the business topics or tables.

Envelope fields: `eventId`, `eventType`, `eventVersion`, `occurredAt`, `claimId`, `correlationId`, `payload`. Kafka key is `claimId`.

| Topic | Producer |
| --- | --- |
| `claim.received` | claim-intake |
| `claim.approved` | claim-adjudication |
| `claim.denied` | claim-adjudication |
| `payment.completed` | claim-payment |
| `claim.received.dlt` | claim-adjudication consumer |
| `claim.approved.dlt` | claim-payment consumer |

| Database | Tables |
| --- | --- |
| intake | `claims` (`idempotency_key` unique), `claim_view`, `inbox`, `outbox` |
| adjudication | `policy_catalog`, `decisions` (`claim_id` unique), `dead_letters`, `inbox`, `outbox` |
| payment | `payments` (`claim_id` unique, `source_event_id`), `ledger_entries` (`reference` unique, `pay-{claimId}`), `dead_letters`, `inbox`, `outbox` |

`claim_view` columns: submission fields and `received_at` (M2); `decision_outcome`, `reason_code`, `rule_trace`, `payable_amount_cents`, `decided_at` (M3); `payment_id`, `payment_status`, `ledger_ref`, `paid_at` (M4).

Rules for M3, first failure wins: `POLICY_NOT_FOUND`, then `POLICY_LAPSED`, then `OVER_LIMIT`, then `BELOW_DEDUCTIBLE`. An approval sets payable amount to claimed amount minus deductible.

Payment commits for M4 are three separate transactions: insert `PENDING`, commit the ledger post, then the completion transaction.

## Read path

The console's list and timeline come from `claim-intake`. Dead-letter counts come from the service that consumed the bad message.

| Need | API | Owner | Added |
| --- | --- | --- | --- |
| Claim list | `GET /claims` | intake, reads `claim_view` | M5 |
| Timeline | `GET /claims/{id}/timeline` | intake, reads `claim_view` | M5 |
| Submission | `GET /claims/{id}` | intake, reads `claims` | M2 |
| Received DLT | `GET /ops/dead-letters` and `POST /ops/dead-letters/{id}/replay` | adjudication | M3 |
| Approved DLT | `GET /ops/dead-letters` and `POST /ops/dead-letters/{id}/replay` | payment | M4 |
| Stale `PENDING` sweep | `POST /ops/payments/recover-stale` | payment | M4 |

`GET /ops/dead-letters` returns the topic, the count of rows with `replayed_at` null, and those rows. The console calls intake for the claim screens and the two ops APIs for the two counts.

How the view stays current:

- M2 inserts the `claim_view` row in the same transaction as `claims` and the `claim.received` outbox row.
- M3: intake consumes `claim.approved` and `claim.denied`, and updates the decision columns in the same transaction as its inbox row.
- M4: intake consumes `payment.completed`, and updates the payment columns in the same transaction as its inbox row.
- M5 caches `GET /claims/{id}/timeline` in Redis. A miss reads `claim_view`.

Trade-offs:

- Calling all three services for each screen keeps writes local and makes the list and timeline a join in the browser. A claim that has been received, decided, and paid has no single row to page through. Rejected for the list and timeline.
- A new query service could subscribe to every topic. That is a fourth runtime and another database. Rejected.
- `claim_view` on intake gives one list and one timeline, and the list includes claims that are not decided yet. The view lags behind Kafka by one consumer poll. Intake already stores every claim, so it is the service that can show a complete list. Chosen.
- Copying dead letters into `claim_view` would make one API for the counts and would show a stale operations signal. The count stays on adjudication and payment, which already write `dead_letters` when they divert a message. Chosen.

## Delivery failures

Validation runs before any business write. A business denial is a normal `claim.denied` event, not a dead letter.

Poison messages are diverted on the first failure. Retrying them cannot succeed:

- body is not JSON or does not match the envelope
- `eventVersion` is not `1`
- `eventId`, `eventType`, or `claimId` is missing
- a money field is missing, fractional, or negative
- `claim.received` is missing a required claim field

Transient failures retry up to 5 times with backoff. They are diverted only when the attempts are exhausted:

- database connection or deadlock
- ledger port throws a retryable error
- the one-shot demo fault

On divert, the consumer inserts `dead_letters` (original topic, `event_id`, payload, error class, `POISON` or `TRANSIENT`, attempts, `created_at`, `replayed_at` null), publishes the original envelope to that consumer's DLT, then commits the offset.

Replay is `POST /ops/dead-letters/{id}/replay`. It republishes the stored envelope to the original topic with the same `eventId` and the claim id as the key, then sets `replayed_at`. The row stays. A second replay is another normal delivery. Replay of a completed payment does not post the ledger again. Replay of a `PENDING` payment uses the resume path below.

## M1 — Skeleton

Status: **Done**

- [x] Docker Compose runs Postgres, Kafka in KRaft mode, and Redis
- [x] `claim-intake` is a Java 21 Spring Boot app with its own database, Flyway, and a health check
- [x] `claim-adjudication` is a Java 21 Spring Boot app with its own database, Flyway, and a health check
- [x] `claim-payment` is a Java 21 Spring Boot app with its own database, Flyway, and a health check
- [x] Compose wires each app to its own database, the broker, and Redis
- [x] README states how to boot the stack and how to see the three health checks
- [x] Testcontainers test: each app can open its database and reach the broker
- [x] GitHub Actions workflow runs that connectivity test on push and pull request, with JDK 21 and Docker available
- [x] `docs/adr/` contains an accepted ADR for each of these: three services and a database per service; polling outbox; Postgres unique keys as the payment lock; straight-through rules; intake `claim_view` for list and timeline; poison messages, transient retries, DLT replay, and stale `PENDING` recovery

Exit checks:

- [x] `docker compose up` brings up infrastructure and the three apps
- [x] No claim API, no business topic, and no Angular app exist yet
- [x] The connectivity test passes locally and in GitHub Actions
- [x] Later milestones add their tests to this same workflow

## M2 — Intake

Status: **Done**

- [x] `POST /claims` requires `Idempotency-Key`
- [x] The same key and the same body return the original claim
- [x] The same key with a different body returns 409
- [x] A unique-key conflict on insert re-reads by idempotency key: matching body returns the original claim, different body returns 409
- [x] `GET /claims/{id}` returns the stored claim submission
- [x] The claim row, the `claim_view` submission row, and the `claim.received` outbox row commit in one transaction
- [x] The outbox relay publishes `claim.received` with the claim id as the Kafka key
- [x] A relay crash after the Kafka send and before `published_at` is set publishes a duplicate, and the outbox row still ends published
- [x] Each service exposes Swagger UI and `/v3/api-docs`

Tests:

- [x] Duplicate submit with the same key creates one claim and one outbox row
- [x] Same key and a different body returns 409 and does not write a second claim
- [x] Two concurrent requests with the same key and the same body, both started before either insert commits, create one claim and one outbox row, and both responses return that claim
- [x] Relay republish leaves a single outbox row marked published

Exit checks:

- [x] Intake tests pass, including the concurrent same-key test, and CI runs them
- [x] Adjudication and payment still have no business behavior
- [x] `GET /claims` and `GET /claims/{id}/timeline` do not exist yet

## M3 — Adjudication

Status: **Done**

- [x] Seeded synthetic policies live in `policy_catalog` (term, status, coverage limit, deductible)
- [x] Reason-code precedence is fixed. Evaluation stops at the first failure: `POLICY_NOT_FOUND`, then `POLICY_LAPSED`, then `OVER_LIMIT`, then `BELOW_DEDUCTIBLE`. `ruleTrace` lists the rules checked, including the failing one. The reason code is that failure.
- [x] Consumer reads `claim.received` and writes the inbox row in the same transaction as the decision
- [x] A replayed `eventId` is acknowledged and does not write a second decision
- [x] `decisions.claim_id` is unique, so a second event id for the same claim is a no-op
- [x] Approve path writes `claim.approved` to the outbox with `decisionId`, `payableAmountCents`, and `ruleTrace`
- [x] Deny path writes `claim.denied` with `decisionId`, `reasonCode`, and `ruleTrace`
- [x] Poison and transient `claim.received` failures follow the delivery-failure rules, and a diverted message is stored in adjudication `dead_letters` before it is published to `claim.received.dlt`
- [x] `GET /ops/dead-letters` returns the unreplayed count and rows. `POST /ops/dead-letters/{id}/replay` republishes the stored envelope with the same `eventId` and sets `replayed_at`
- [x] Intake consumes `claim.approved` and `claim.denied` and updates `claim_view` decision columns in the same transaction as the intake inbox row

Tests:

- [x] Active in-limit claim produces one approval and payable amount equals claimed amount minus deductible
- [x] `POLICY_NOT_FOUND`, `POLICY_LAPSED`, `OVER_LIMIT`, and `BELOW_DEDUCTIBLE` each produce one denial and no approval
- [x] A lapsed policy whose amount is also over the limit and below the deductible is denied with `POLICY_LAPSED` only
- [x] Redelivery of the same event does not insert a second decision
- [x] A different event id for a claim that already has a decision does not insert a second decision
- [x] A denied claim emits `claim.denied` only
- [x] A poison event creates one `dead_letters` row, reaches `claim.received.dlt`, and leaves `decisions` unchanged
- [x] A transient failure that then succeeds does not write `dead_letters`
- [x] Replay of a stored `claim.received` publishes the same `eventId` again, and a second decision is not inserted

Exit checks:

- [x] Adjudication tests pass and CI runs them
- [x] Payment still creates no payment row

## M4 — Payment guarantee

Status: **Done**

Three commits, in this order. The inbox row is not written before the third.

1. Reserve. Insert `payments` as `PENDING` with `claim_id` and `source_event_id`, then commit. A unique `claim_id` conflict reloads the existing row.
2. Ledger. Post `pay-{claimId}` and commit that transaction on its own. An existing reference returns the original row.
3. Complete, only when step 2 has committed. One transaction runs `UPDATE payments SET status = 'COMPLETED' WHERE claim_id = ? AND status = 'PENDING'`, inserts the inbox row for the event being completed, and inserts the `payment.completed` outbox row. Zero rows updated means this attempt writes no outbox row and commits nothing.

A redelivered `claim.approved` that finds `PENDING` skips the insert and runs the ledger post and the conditional completion. A delivery that finds `COMPLETED` writes an inbox row for its own `eventId` in a no-op transaction, does not post the ledger, and does not write outbox. Recovery uses `source_event_id` and the same resume path.

- [x] Consumer implements the three commits above
- [x] A redelivered approval for a `PENDING` payment resumes it
- [x] The inbox row is written in the completion transaction, not in the reserve transaction
- [x] Completion is conditional on `PENDING`
- [x] The ledger post commits in its own transaction
- [x] A second approval event id for a `COMPLETED` claim does not post the ledger again
- [x] A denied claim never creates a payment row
- [x] Poison and transient `claim.approved` failures follow the delivery-failure rules. Poison is diverted before the reserve insert. An exhausted transient failure may leave `PENDING`, and the diverted message is stored in payment `dead_letters` and published to `claim.approved.dlt`
- [x] `GET /ops/dead-letters` and `POST /ops/dead-letters/{id}/replay` behave as defined under delivery failures
- [x] `POST /ops/payments/recover-stale` resumes every `PENDING` payment older than `claimflow.payment.stale-after` through the ledger post and the conditional completion
- [x] The demo fault throws once after the ledger commit and before the completion transaction, then disarms, so the next attempt can complete
- [x] The demo fault is off unless explicitly enabled
- [x] Intake consumes `payment.completed` and updates `claim_view` payment columns in the same transaction as the intake inbox row

Failure tests:

- [x] The same `claim.approved` delivered five times creates one `COMPLETED` payment and one ledger row
- [x] Two `claim.approved` events with different event ids and the same claim id create one payment and one ledger row
- [x] A redelivery that finds `PENDING` and no inbox row resumes, posts no second ledger row, and writes the inbox row only in the completion transaction
- [x] Crash after the ledger commit and before completion, then resume: still one ledger row, and the payment ends `COMPLETED`
- [x] A completion update that matches zero rows writes no second `payment.completed` outbox row
- [x] Crash after the Kafka send and before the payment outbox row is marked published: the consumer sees the inbox row and the ledger row count stays the same
- [x] A poison approval creates one `dead_letters` row, lands on `claim.approved.dlt`, and leaves `payments` empty
- [x] A transient ledger error that succeeds on a later attempt writes no `dead_letters` row and completes one payment
- [x] A transient failure that exhausts 5 attempts writes one `TRANSIENT` dead letter, leaves the payment `PENDING` if it was already reserved, and does not complete it
- [x] Replay of that dead letter resumes the `PENDING` payment, completes it once, and a second replay does not add a ledger row
- [x] Stale-`PENDING` recovery completes a row that has a committed ledger entry and no inbox row, and the ledger still has one row
- [x] Stale-`PENDING` recovery posts a missing ledger entry once and then completes that payment
- [x] The demo fault fires on the first attempt only; the following attempt completes the same payment with one ledger row
- [x] A denied claim has no payment row and no ledger row

Exit checks:

- [x] Every failure test above passes and CI runs them
- [x] The console is still absent

Live verification: all three Compose services became healthy; each service returned HTTP 200 for health, Swagger UI, and OpenAPI docs. An approved synthetic claim reached `COMPLETED` with exactly one payment and ledger row; a denied claim had no payment or ledger rows. Payment dead-letter and stale-recovery APIs responded successfully.

## M5 — Operations console

Status: **Done**

- [x] `GET /claims` lists `claim_view`, newest first
- [x] `GET /claims/{id}/timeline` returns received, decision, and payment or denial, including the reason code and rule trace
- [x] Angular app submits a claim through `POST /claims`
- [x] Claim list uses `GET /claims`
- [x] Claim detail uses `GET /claims/{id}/timeline`
- [x] Duplicate submit shows the original claim and one payment
- [x] Dead-letter counts come from adjudication `GET /ops/dead-letters` and payment `GET /ops/dead-letters`
- [x] Redis caches the timeline response. An empty cache still serves the timeline from `claim_view`

Verification:

- [x] Browser pass: submit a claim, see it approved and paid once
- [x] Browser pass: submit a claim that the rules deny, and see no payment
- [x] Browser pass: submit the same idempotency key twice, and see one claim and one payment
- [x] Browser pass: enable the one-shot demo fault, then show one ledger row after the retry
- [x] Browser pass: a diverted message increases the owning service's unreplayed count, and replay clears it from that count

Exit checks:

- [x] The five browser passes above were exercised
- [x] M4 failure tests still pass
- [x] CI runs the console build

## Progress log

| Date | Change |
| --- | --- |
| 2026-12-25 | Checklist created. All milestones to do. Locked decisions recorded. |
| 2026-12-25 | Before M1: payment resume and completion transaction, delivery failures and recovery, intake read path, concurrent intake test, reason-code precedence, CI, and `docs/adr`. |
| 2026-12-25 | M1 completed: Compose infrastructure and three service skeletons are healthy; connectivity tests pass locally and through the Maven wrapper. |
| 2026-12-25 | M2 completed: intake idempotency, concurrent submit, outbox relay, Swagger UI, and live replay behavior pass. |
| 2026-12-25 | M3 completed: adjudication, retries/DLT/replay, decision projection, full Maven verification, and Compose claim-flow smoke test pass. |
| 2026-12-25 | M4 completed: payment reservation/ledger/completion guarantees, DLT/replay, stale recovery, one-shot fault, intake payment projection, full Maven verification, and Compose approve/deny smoke tests pass. |
| 2026-12-25 | M5 completed: intake list/timeline APIs with Redis caching, Angular operations console, demo payment fault controls, CI checks, and README updates. Maven, Angular tests/build, Compose health, and all five browser scenarios passed; a malformed test event was diverted to the payment DLT and replayed from the console without duplicating its completed payment. |
