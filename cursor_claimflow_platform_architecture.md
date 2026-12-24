# Claimflow platform architecture
_Exported on 12/25/2026 at 00:58:43 GMT+5:30 from Grok Build (3.36.4)_

---

**User**

We're building claimflow-platform, a portfolio project using
synthetic data only.

Goal: event-driven insurance claim processing.
Stack: Java 21, Spring Boot, Kafka, Postgres, Redis, Angular,
Docker Compose.

Must demonstrate: no claim is ever paid twice, even with
duplicate events, retries or a crashed service. Use idempotency
keys, a transactional outbox and a dead-letter queue.

Before writing code:
1. Ask me about anything unclear.
2. Propose the service boundaries, event schemas and data model,
   with trade-offs. Start with no more than 3 services.
3. Break the work into small milestones, each runnable and tested.

Wait for my approval before implementing each milestone.
Include failure tests that prove the duplicate-payment guarantee.

---

**Grok Build**

I'll look at what's already in the repo so the proposal matches this project, then I'll ask only the decisions that change the design.

The repo is only a README, an MIT license, and a JDK switcher. Nothing in the domain is built yet, so this is a design proposal only — no code until you approve a milestone.

Three backend services match the README (intake, rules, payment). The Angular app is an operations console in front of them, not a fourth service. Each service has its own Postgres database. Kafka is the only path between them.

## Services

| Service | Owns | Talks to others by |
|---|---|---|
| **claim-intake** | The claim as submitted, and the HTTP idempotency key | Publishes `claim.received` |
| **claim-adjudication** | One decision per claim, from seeded rules | Consumes `claim.received`, publishes `claim.approved` or `claim.denied` |
| **claim-payment** | One payment per claim, and a synthetic ledger | Consumes `claim.approved`, publishes `payment.completed` |

The console calls the three HTTP APIs. It never writes to Kafka.

```
POST /claims
    → claim-intake  (claim + outbox, one transaction)
        → claim.received
            → claim-adjudication  (decision + outbox, one transaction)
                → claim.approved | claim.denied
                    → claim-payment  (reserve claim, post ledger, then complete)
                        → payment.completed
```

A crashed consumer is redelivered by Kafka. A crashed outbox relay publishes the same event again. Both are safe only because the database rejects a second decision and a second payment.

## Why a claim is paid once

Delivery is at-least-once. The guarantee is in the database, in this order:

1. **HTTP idempotency.** `POST /claims` requires `Idempotency-Key`. The same key and body return the original claim. The same key with a different body returns 409. One outbox row either way.
2. **Transactional outbox.** The claim, decision, or payment row and the outbox row commit together. A process that dies before commit leaves neither. A relay that dies after the Kafka send and before it marks the row published sends a duplicate, which the next step absorbs.
3. **Inbox.** Each consumer inserts `(consumer, event_id)` in the same transaction as its business write. A replayed event hits that unique key and is acknowledged with no second write.
4. **Business key, which is the real lock.** `decisions.claim_id` is unique. `payments.claim_id` is unique. Two different approval events for one claim still produce one payment. An inbox alone cannot do that, because the event ids differ.
5. **Deterministic ledger reference.** The synthetic ledger records `pay-{claimId}`. The payment service inserts `PENDING` first, posts the ledger second, then marks `COMPLETED` and writes the outbox. A crash after the ledger post and before `COMPLETED` retries the post; the ledger returns the existing transfer.

Redis caches the claim view for the console. It is not on the payment path. A lost Redis key must not be able to pay someone twice.

Poison messages retry, then land on `<topic>.dlt`. A dead-lettered approval creates no payment.

## Event envelope

Every message uses the same envelope. The Kafka key is `claimId`, so one claim stays in order.

```json
{
  "eventId": "7c1e0a2e-1b4a-4d6e-9f0a-3a6b8c2d1e90",
  "eventType": "claim.approved",
  "eventVersion": 1,
  "occurredAt": "2026-12-25T00:00:00Z",
  "claimId": "3f1c9a40-8b2e-4c11-9d77-6a5b4c3d2e10",
  "correlationId": "client idempotency key",
  "payload": {}
}
```

| eventType | Payload |
|---|---|
| `claim.received` | policyNumber, claimantName, incidentDate, claimedAmountCents, description |
| `claim.approved` | decisionId, payableAmountCents, ruleTrace |
| `claim.denied` | decisionId, reasonCode, ruleTrace |
| `payment.completed` | paymentId, ledgerRef, amountCents |
| `*.dlt` | original envelope plus error class and retry count |

Amounts are integer cents in USD. Rule trace is a short list of rule ids, so the console can show why a claim was denied.

## Data model

**intake**

- `claims` — id, idempotency_key UNIQUE, payload hash, policy_number, claimant_name, incident_date, claimed_amount_cents, description, created_at
- `outbox` — id, aggregate_id, event_type, payload, created_at, published_at

**adjudication**

- `policy_catalog` — seeded synthetic policies: term, status, coverage limit, deductible
- `decisions` — id, claim_id UNIQUE, outcome, reason_code, payable_amount_cents, rule_trace, created_at
- `inbox`, `outbox`

Rules in the first version, all in code: policy active on the incident date, claimed amount within the coverage limit, payable amount = claimed amount minus deductible and greater than zero. Reason codes: `POLICY_NOT_FOUND`, `POLICY_LAPSED`, `OVER_LIMIT`, `BELOW_DEDUCTIBLE`.

**payment**

- `payments` — id, claim_id UNIQUE, amount_cents, status (`PENDING` or `COMPLETED`), ledger_ref UNIQUE, created_at, completed_at
- `ledger_entries` — reference UNIQUE (`pay-{claimId}`), payment_id, amount_cents, posted_at
- `inbox`, `outbox`

Outbox relay: poll `published_at IS NULL` with `FOR UPDATE SKIP LOCKED`, publish, then set `published_at`.

## Trade-offs

- **Three processes, three databases.** You can stop payment, restart it, and watch one ledger row survive. A modular monolith would be less to run and would blur the crash story.
- **Polling outbox.** It lives inside the service that writes the row, and the duplicate it creates is the thing the failure tests assert on. Debezium would shorten the publish delay and add a fourth runtime plus connector operations.
- **Idempotent consumer plus a unique claim id.** Kafka idempotent producers and transactions cut duplicates; they do not define “one payment per claim” if two legitimate events both say pay. The unique key does.
- **Ledger inside claim-payment, behind a port.** A fourth “bank” service would make the crash more physical and break the three-service cap. Tests force a failure on that port between post and commit, which is the same window.
- **Straight-through rules.** No adjuster queue until you ask for one. A manual approval step adds a person to the demo and another event that must also be unable to pay twice.
- **No login.** The console is open on localhost. An identity provider would dominate the early milestones without touching the payment guarantee.

## Milestones

Each one boots with Docker Compose and has automated tests before the next starts.

**M1 — Skeleton.** Compose for Postgres, Kafka (KRaft), and Redis. Three Spring Boot apps with health checks and Flyway. One Testcontainers test that the broker and databases accept a connection. No claim behavior yet.

**M2 — Intake.** `POST /claims` and `GET /claims/{id}`. Idempotency key and outbox in one transaction. Relay publishes `claim.received`. Tests: same key returns the same claim and one outbox row; same key with a different body returns 409; relay crash republishes.

**M3 — Adjudication.** Seeded policies, rules above, one decision per claim, outbox for approved and denied. Tests: redelivery does not insert a second decision; a second event id for the same claim is a no-op; deny path emits `claim.denied` and never calls payment.

**M4 — Payment guarantee.** This is the milestone that proves the claim. Failure tests:

- the same `claim.approved` delivered five times creates one `COMPLETED` payment and one ledger row
- two approval events with different event ids and the same claim id create one payment
- crash after the ledger post and before `COMPLETED`, then retry: still one ledger row, payment ends `COMPLETED`
- crash after the Kafka send and before the outbox is marked published: consumer inbox ignores the duplicate
- a poison approval retries, lands on `claim.approved.dlt`, and leaves `payments` empty
- a denied claim has no payment row

**M5 — Console.** Angular: submit a claim, list claims, open a timeline (received, decision, payment or denial), and show a dead-letter count. Browser check of that path, including a duplicate submit that does not create a second payment.

I would start with M1 only after you approve the boundaries above. A few choices change the shape of M3–M5, so I want those settled first.

**Decisions before M1**

> **How should a claim be approved in the first version? This decides the events claim-adjudication publishes and whether the console needs an adjuster action.**
> - Straight-through rules only: approve or deny in code, no human step (recommended) ✔
> - Auto-approve small claims; claims over a threshold wait for an adjuster in the console

> **When should the Angular console appear? The payment guarantee does not depend on it.**
> - After M4, once the duplicate-payment tests are green (recommended) ✔
> - A thin submit-and-list screen as soon as intake exists, then deepen it after payment

> **How should we show the crash window between ledger post and payment complete?**
> - Automated tests plus a demo fault hook so a live retry can be shown (recommended) ✔
> - Automated tests only; no runtime fault hook

Straight-through rules, the console after the payment tests, and a demo fault hook are locked. The three-service design stands as proposed.

**M1** is the only work I will do next, and only after you say to start it.

* Docker Compose brings up Postgres, Kafka in KRaft mode, and Redis.
* Three Spring Boot 21 apps — `claim-intake`, `claim-adjudication`, and `claim-payment` — each with its own database, Flyway, and a health check.
* No claim API, no topics with business events, and no Angular app yet.
* One Testcontainers test proves each app can reach its database and the broker.

Say when to start M1.

---

**User**

First create an implementation check list md. Strictly follow this to track the progress. As and when a feature is completed, Acordingly the to be done and in progress ones, mark it in this md file.

---

**Grok Build**

The design is settled and nothing is built yet, so I'll add a checklist that records those decisions and leaves every milestone as to-do until work actually starts.

`IMPLEMENTATION-CHECKLIST.md` is at the repo root. Every milestone is **To do**. Nothing is in progress.

The file is the progress tracker from here on:

- `[ ]` to do, `[~]` in progress, `[x]` done
- Only one milestone is in progress at a time, and the next one starts only after you approve it and the previous one is done
- A feature is marked in progress when work starts, and done when it is implemented and its tests pass
- A milestone is marked done only when every feature and exit check under it is done

M1 through M5 are listed with the locked decisions, the event and table names, and the M4 failure tests that prove a claim is paid once. The progress log has one entry for today, recording that the checklist was created.

---

**User**

Before M1, update IMPLEMENTATION-CHECKLIST.md. Show me the diff
and write no code yet.

1. M4: a redelivered approval with a PENDING payment resumes it.
   Inbox row is written in the completion transaction. Completion
   is conditional on PENDING. Ledger post commits separately.
2. M4: separate transient errors from poison messages, define DLT
   replay and stale-PENDING recovery, and add tests for both.
   The demo fault fires once, so the retry can succeed.
3. Propose how M5 gets the claim list, timeline and DLT counts,
   with trade-offs. Add the APIs and tables to the right milestones.
4. M2: add a concurrent same-key test.
5. M3: define reason code precedence.
6. M1: add GitHub Actions CI and a docs/adr folder.

---

**Grok Build**

The checklist is the only file I will change. I'll read it, then revise the M1–M5 items to match the transaction, failure, and read-path rules you listed.

The payment and read-path rules change several milestones, so I’m saving the current checklist and then updating only that file.

Only `IMPLEMENTATION-CHECKLIST.md` changed. No application code was added. Every milestone is still **To do**.

The console reads the claim list and timeline from an intake `claim_view`. Dead-letter counts stay on the service that consumed the message. A browser-side join across the three services would leave no single row to page through. A separate query service would be a fourth runtime. Copying dead letters into the claim view would make the operations count stale.

Payment processing is three commits: reserve `PENDING`, commit the ledger post, then complete. The inbox row is written only in that completion transaction, and the completion update matches `PENDING`. A redelivery that finds `PENDING` resumes. The demo fault throws once after the ledger commit, then disarms.

```diff
diff --git a/IMPLEMENTATION-CHECKLIST.md b/IMPLEMENTATION-CHECKLIST.md
index 0d06a9a..b298ad9 100644
--- a/IMPLEMENTATION-CHECKLIST.md
+++ b/IMPLEMENTATION-CHECKLIST.md
@@ -34,12 +34,13 @@ Rules:
 - [x] One Postgres database per service. Kafka is the only path between services.
 - [x] Straight-through rules. No adjuster queue and no manual approval event.
 - [x] Console work starts after M4. No Angular app before the payment tests are green.
-- [x] Duplicate-payment proof is automated tests plus a demo fault hook between ledger post and payment complete.
+- [x] Duplicate-payment proof is automated tests plus a one-shot demo fault after the ledger commit and before completion.
 - [x] Polling transactional outbox (`FOR UPDATE SKIP LOCKED`). No Debezium.
-- [x] Postgres unique keys are the payment guarantee. Redis caches the claim view for the console and is not on the payment path.
+- [x] Postgres unique keys are the payment guarantee. Redis caches the claim timeline for the console and is not on the payment path.
 - [x] Amounts are integer USD cents.
 - [x] No login. The console talks to localhost APIs.
 - [x] Synthetic data only. No real payment network and no real personal data.
+- [x] The console reads list and timeline from an intake `claim_view`. Dead-letter counts stay in the service that owns that consumer.

 ## Out of scope

@@ -47,6 +48,7 @@ Rules:
 - Authentication, authorization, and multi-tenancy
 - Debezium or any other CDC connector
 - A separate bank service
+- A fourth service or a separate query database for the console
 - Kafka transactions as the proof that a claim is paid once
 - Using Redis as an idempotency lock

@@ -67,13 +69,66 @@ Envelope fields: `eventId`, `eventType`, `eventVersion`, `occurredAt`, `claimId

 | Database | Tables |
 | --- | --- |
-| intake | `claims` (`idempotency_key` unique), `outbox` |
-| adjudication | `policy_catalog`, `decisions` (`claim_id` unique), `inbox`, `outbox` |
-| payment | `payments` (`claim_id` unique), `ledger_entries` (`reference` unique, `pay-{claimId}`), `inbox`, `outbox` |
+| intake | `claims` (`idempotency_key` unique), `claim_view`, `inbox`, `outbox` |
+| adjudication | `policy_catalog`, `decisions` (`claim_id` unique), `dead_letters`, `inbox`, `outbox` |
+| payment | `payments` (`claim_id` unique, `source_event_id`), `ledger_entries` (`reference` unique, `pay-{claimId}`), `dead_letters`, `inbox`, `outbox` |

-Rules for M3: policy exists and is active on the incident date, claimed amount is within the coverage limit, payable amount is claimed amount minus deductible and is greater than zero. Reason codes: `POLICY_NOT_FOUND`, `POLICY_LAPSED`, `OVER_LIMIT`, `BELOW_DEDUCTIBLE`.
+`claim_view` columns: submission fields and `received_at` (M2); `decision_outcome`, `reason_code`, `rule_trace`, `payable_amount_cents`, `decided_at` (M3); `payment_id`, `payment_status`, `ledger_ref`, `paid_at` (M4).

-Payment order for M4: insert `PENDING` (unique `claim_id`), post the ledger with reference `pay-{claimId}`, then in one transaction mark `COMPLETED` and write the outbox row.
+Rules for M3, first failure wins: `POLICY_NOT_FOUND`, then `POLICY_LAPSED`, then `OVER_LIMIT`, then `BELOW_DEDUCTIBLE`. An approval sets payable amount to claimed amount minus deductible.
+
+Payment commits for M4 are three separate transactions: insert `PENDING`, commit the ledger post, then the completion transaction.
+
+## Read path
+
+The console's list and timeline come from `claim-intake`. Dead-letter counts come from the service that consumed the bad message.
+
+| Need | API | Owner | Added |
+| --- | --- | --- | --- |
+| Claim list | `GET /claims` | intake, reads `claim_view` | M5 |
+| Timeline | `GET /claims/{id}/timeline` | intake, reads `claim_view` | M5 |
+| Submission | `GET /claims/{id}` | intake, reads `claims` | M2 |
+| Received DLT | `GET /ops/dead-letters` and `POST /ops/dead-letters/{id}/replay` | adjudication | M3 |
+| Approved DLT | `GET /ops/dead-letters` and `POST /ops/dead-letters/{id}/replay` | payment | M4 |
+| Stale `PENDING` sweep | `POST /ops/payments/recover-stale` | payment | M4 |
+
+`GET /ops/dead-letters` returns the topic, the count of rows with `replayed_at` null, and those rows. The console calls intake for the claim screens and the two ops APIs for the two counts.
+
+How the view stays current:
+
+- M2 inserts the `claim_view` row in the same transaction as `claims` and the `claim.received` outbox row.
+- M3: intake consumes `claim.approved` and `claim.denied`, and updates the decision columns in the same transaction as its inbox row.
+- M4: intake consumes `payment.completed`, and updates the payment columns in the same transaction as the intake inbox row.
+- M5 caches `GET /claims/{id}/timeline` in Redis. A miss reads `claim_view`.
+
+Trade-offs:
+
+- Calling all three services for each screen keeps writes local and makes the list and timeline a join in the browser. A claim that has been received, decided, and paid has no single row to page through. Rejected for the list and timeline.
+- A new query service could subscribe to every topic. That is a fourth runtime and another database. Rejected.
+- `claim_view` on intake gives one list and one timeline, and the list includes claims that are not decided yet. The view lags behind Kafka by one consumer poll. Intake already stores every claim, so it is the service that can show a complete list. Chosen.
+- Copying dead letters into `claim_view` would make one API for the counts and would show a stale operations signal. The count stays on adjudication and payment, which already write `dead_letters` when they divert a message. Chosen.
+
+## Delivery failures
+
+Validation runs before any business write. A business denial is a normal `claim.denied` event, not a dead letter.
+
+Poison messages are diverted on the first failure. Retrying them cannot succeed:
+
+- body is not JSON or does not match the envelope
+- `eventVersion` is not `1`
+- `eventId`, `eventType`, or `claimId` is missing
+- a money field is missing, fractional, or negative
+- `claim.received` is missing a required claim field
+
+Transient failures retry up to 5 times with backoff. They are diverted only when the attempts are exhausted:
+
+- database connection or deadlock
+- ledger port throws a retryable error
+- the one-shot demo fault
+
+On divert, the consumer inserts `dead_letters` (original topic, `event_id`, payload, error class, `POISON` or `TRANSIENT`, attempts, `created_at`, `replayed_at` null), publishes the original envelope to that consumer's DLT, then commits the offset.
+
+Replay is `POST /ops/dead-letters/{id}/replay`. It republishes the stored envelope to the original topic with the same `eventId` and the claim id as the key, then sets `replayed_at`. The row stays. A second replay is another normal delivery. Replay of a completed payment does not post the ledger again. Replay of a `PENDING` payment uses the resume path below.

 ## M1 — Skeleton

@@ -86,12 +141,15 @@ Status: **To do**
 - [ ] Compose wires each app to its own database, the broker, and Redis
 - [ ] README states how to boot the stack and how to see the three health checks
 - [ ] Testcontainers test: each app can open its database and reach the broker
+- [ ] GitHub Actions workflow runs that connectivity test on push and pull request, with JDK 21 and Docker available
+- [ ] `docs/adr/` contains an accepted ADR for each of these: three services and a database per service; polling outbox; Postgres unique keys as the payment lock; straight-through rules; intake `claim_view` for list and timeline; poison messages, transient retries, DLT replay, and stale `PENDING` recovery

 Exit checks:

 - [ ] `docker compose up` brings up infrastructure and the three apps
 - [ ] No claim API, no business topic, and no Angular app exist yet
-- [ ] The connectivity test passes
+- [ ] The connectivity test passes locally and in GitHub Actions
+- [ ] Later milestones add their tests to this same workflow

 ## M2 — Intake

@@ -100,8 +158,9 @@ Status: **To do**
 - [ ] `POST /claims` requires `Idempotency-Key`
 - [ ] The same key and the same body return the original claim
 - [ ] The same key with a different body returns 409
-- [ ] `GET /claims/{id}` returns the stored claim
-- [ ] The claim row and the `claim.received` outbox row commit in one transaction
+- [ ] A unique-key conflict on insert re-reads by idempotency key: matching body returns the original claim, different body returns 409
+- [ ] `GET /claims/{id}` returns the stored claim submission
+- [ ] The claim row, the `claim_view` submission row, and the `claim.received` outbox row commit in one transaction
 - [ ] The outbox relay publishes `claim.received` with the claim id as the Kafka key
 - [ ] A relay crash after the Kafka send and before `published_at` is set publishes a duplicate, and the outbox row still ends published

@@ -109,91 +168,125 @@ Tests:

 - [ ] Duplicate submit with the same key creates one claim and one outbox row
 - [ ] Same key and a different body returns 409 and does not write a second claim
+- [ ] Two concurrent requests with the same key and the same body, both started before either insert commits, create one claim and one outbox row, and both responses return that claim
 - [ ] Relay republish leaves a single outbox row marked published

 Exit checks:

-- [ ] Intake tests pass
+- [ ] Intake tests pass, including the concurrent same-key test, and CI runs them
 - [ ] Adjudication and payment still have no business behavior
+- [ ] `GET /claims` and `GET /claims/{id}/timeline` do not exist yet

 ## M3 — Adjudication

 Status: **To do**

 - [ ] Seeded synthetic policies live in `policy_catalog` (term, status, coverage limit, deductible)
+- [ ] Reason-code precedence is fixed. Evaluation stops at the first failure: `POLICY_NOT_FOUND`, then `POLICY_LAPSED`, then `OVER_LIMIT`, then `BELOW_DEDUCTIBLE`. `ruleTrace` lists the rules checked, including the failing one. The reason code is that failure.
 - [ ] Consumer reads `claim.received` and writes the inbox row in the same transaction as the decision
 - [ ] A replayed `eventId` is acknowledged and does not write a second decision
 - [ ] `decisions.claim_id` is unique, so a second event id for the same claim is a no-op
 - [ ] Approve path writes `claim.approved` to the outbox with `decisionId`, `payableAmountCents`, and `ruleTrace`
 - [ ] Deny path writes `claim.denied` with `decisionId`, `reasonCode`, and `ruleTrace`
-- [ ] Poison `claim.received` messages retry and then land on `claim.received.dlt`
+- [ ] Poison and transient `claim.received` failures follow the delivery-failure rules, and a diverted message is stored in adjudication `dead_letters` before it is published to `claim.received.dlt`
+- [ ] `GET /ops/dead-letters` returns the unreplayed count and rows. `POST /ops/dead-letters/{id}/replay` republishes the stored envelope with the same `eventId` and sets `replayed_at`
+- [ ] Intake consumes `claim.approved` and `claim.denied` and updates `claim_view` decision columns in the same transaction as the intake inbox row

 Tests:

 - [ ] Active in-limit claim produces one approval and payable amount equals claimed amount minus deductible
 - [ ] `POLICY_NOT_FOUND`, `POLICY_LAPSED`, `OVER_LIMIT`, and `BELOW_DEDUCTIBLE` each produce one denial and no approval
+- [ ] A lapsed policy whose amount is also over the limit and below the deductible is denied with `POLICY_LAPSED` only
 - [ ] Redelivery of the same event does not insert a second decision
 - [ ] A different event id for a claim that already has a decision does not insert a second decision
 - [ ] A denied claim emits `claim.denied` only
-- [ ] A poison event reaches `claim.received.dlt` and leaves `decisions` unchanged
+- [ ] A poison event creates one `dead_letters` row, reaches `claim.received.dlt`, and leaves `decisions` unchanged
+- [ ] A transient failure that then succeeds does not write `dead_letters`
+- [ ] Replay of a stored `claim.received` publishes the same `eventId` again, and a second decision is not inserted

 Exit checks:

-- [ ] Adjudication tests pass
+- [ ] Adjudication tests pass and CI runs them
 - [ ] Payment still creates no payment row

 ## M4 — Payment guarantee

 Status: **To do**

-- [ ] Consumer reads `claim.approved` and reserves the claim by inserting `payments` as `PENDING` with `claim_id` unique
-- [ ] Ledger port posts `pay-{claimId}` and treats an existing reference as the original post
-- [ ] `COMPLETED` and the `payment.completed` outbox row commit in one transaction after the ledger post
-- [ ] A second approval event id for the same claim does not post the ledger again
+Three commits, in this order. The inbox row is not written before the third.
+
+1. Reserve. Insert `payments` as `PENDING` with `claim_id` and `source_event_id`, then commit. A unique `claim_id` conflict reloads the existing row.
+2. Ledger. Post `pay-{claimId}` and commit that transaction on its own. An existing reference returns the original row.
+3. Complete, only when step 2 has committed. One transaction runs `UPDATE payments SET status = 'COMPLETED' WHERE claim_id = ? AND status = 'PENDING'`, inserts the inbox row for the event being completed, and inserts the `payment.completed` outbox row. Zero rows updated means this attempt writes no outbox row and commits nothing.
+
+A redelivered `claim.approved` that finds `PENDING` skips the insert and runs the ledger post and the conditional completion. A delivery that finds `COMPLETED` writes an inbox row for its own `eventId` in a no-op transaction, does not post the ledger, and does not write outbox. Recovery uses `source_event_id` and the same resume path.
+
+- [ ] Consumer implements the three commits above
+- [ ] A redelivered approval for a `PENDING` payment resumes it
+- [ ] The inbox row is written in the completion transaction, not in the reserve transaction
+- [ ] Completion is conditional on `PENDING`
+- [ ] The ledger post commits in its own transaction
+- [ ] A second approval event id for a `COMPLETED` claim does not post the ledger again
 - [ ] A denied claim never creates a payment row
-- [ ] Poison `claim.approved` messages retry and then land on `claim.approved.dlt` with no payment row
-- [ ] Demo fault hook fails after the ledger post and before `COMPLETED`, so a live retry can be shown
+- [ ] Poison and transient `claim.approved` failures follow the delivery-failure rules. Poison is diverted before the reserve insert. An exhausted transient failure may leave `PENDING`, and the diverted message is stored in payment `dead_letters` and published to `claim.approved.dlt`
+- [ ] `GET /ops/dead-letters` and `POST /ops/dead-letters/{id}/replay` behave as defined under delivery failures
+- [ ] `POST /ops/payments/recover-stale` resumes every `PENDING` payment older than `claimflow.payment.stale-after` through the ledger post and the conditional completion
+- [ ] The demo fault throws once after the ledger commit and before the completion transaction, then disarms, so the next attempt can complete
+- [ ] The demo fault is off unless explicitly enabled
+- [ ] Intake consumes `payment.completed` and updates `claim_view` payment columns in the same transaction as the intake inbox row

 Failure tests:

 - [ ] The same `claim.approved` delivered five times creates one `COMPLETED` payment and one ledger row
 - [ ] Two `claim.approved` events with different event ids and the same claim id create one payment and one ledger row
-- [ ] Crash after the ledger post and before `COMPLETED`, then retry: still one ledger row, and the payment ends `COMPLETED`
-- [ ] Crash after the Kafka send and before the outbox row is marked published: the consumer inbox ignores the duplicate and the ledger is unchanged
-- [ ] A poison approval lands on `claim.approved.dlt` and `payments` stays empty
+- [ ] A redelivery that finds `PENDING` and no inbox row resumes, posts no second ledger row, and writes the inbox row only in the completion transaction
+- [ ] Crash after the ledger commit and before completion, then resume: still one ledger row, and the payment ends `COMPLETED`
+- [ ] A completion update that matches zero rows writes no second `payment.completed` outbox row
+- [ ] Crash after the Kafka send and before the payment outbox row is marked published: the consumer sees the inbox row and the ledger row count stays the same
+- [ ] A poison approval creates one `dead_letters` row, lands on `claim.approved.dlt`, and leaves `payments` empty
+- [ ] A transient ledger error that succeeds on a later attempt writes no `dead_letters` row and completes one payment
+- [ ] A transient failure that exhausts 5 attempts writes one `TRANSIENT` dead letter, leaves the payment `PENDING` if it was already reserved, and does not complete it
+- [ ] Replay of that dead letter resumes the `PENDING` payment, completes it once, and a second replay does not add a ledger row
+- [ ] Stale-`PENDING` recovery completes a row that has a committed ledger entry and no inbox row, and the ledger still has one row
+- [ ] Stale-`PENDING` recovery posts a missing ledger entry once and then completes that payment
+- [ ] The demo fault fires on the first attempt only; the following attempt completes the same payment with one ledger row
 - [ ] A denied claim has no payment row and no ledger row

 Exit checks:

-- [ ] Every failure test above passes
-- [ ] The demo fault hook is off unless explicitly enabled
+- [ ] Every failure test above passes and CI runs them
 - [ ] The console is still absent

 ## M5 — Operations console

 Status: **To do**

-- [ ] Angular app can submit a claim through `claim-intake`
-- [ ] Claim list shows submitted claims
-- [ ] Claim detail shows the timeline: received, decision, and payment or denial, including the rule trace
-- [ ] Duplicate submit is visible as the original claim, not a second payment
-- [ ] Dead-letter count is visible for `claim.received.dlt` and `claim.approved.dlt`
-- [ ] Redis-backed claim view is a cache; the APIs still return the claim when Redis is empty
+- [ ] `GET /claims` lists `claim_view`, newest first
+- [ ] `GET /claims/{id}/timeline` returns received, decision, and payment or denial, including the reason code and rule trace
+- [ ] Angular app submits a claim through `POST /claims`
+- [ ] Claim list uses `GET /claims`
+- [ ] Claim detail uses `GET /claims/{id}/timeline`
+- [ ] Duplicate submit shows the original claim and one payment
+- [ ] Dead-letter counts come from adjudication `GET /ops/dead-letters` and payment `GET /ops/dead-letters`
+- [ ] Redis caches the timeline response. An empty cache still serves the timeline from `claim_view`

 Verification:

 - [ ] Browser pass: submit a claim, see it approved and paid once
 - [ ] Browser pass: submit a claim that the rules deny, and see no payment
 - [ ] Browser pass: submit the same idempotency key twice, and see one claim and one payment
-- [ ] Browser pass: enable the demo fault hook, show a single ledger row after retry
+- [ ] Browser pass: enable the one-shot demo fault, then show one ledger row after the retry
+- [ ] Browser pass: a diverted message increases the owning service's unreplayed count, and replay clears it from that count

 Exit checks:

-- [ ] The four browser passes above were exercised
+- [ ] The five browser passes above were exercised
 - [ ] M4 failure tests still pass
+- [ ] CI runs the console build

 ## Progress log

 | Date | Change |
 | --- | --- |
 | 2026-12-25 | Checklist created. All milestones to do. Locked decisions recorded. |
+| 2026-12-25 | Before M1: payment resume and completion transaction, delivery failures and recovery, intake read path, concurrent intake test, reason-code precedence, CI, and `docs/adr`. |
```

---

**User**

proceed with M1

---

**Grok Build**

M1 is the skeleton only: Compose, three Spring Boot apps, a connectivity test, GitHub Actions, and the architecture notes. I’ll mark that milestone in progress and check the JDK and Docker setup before adding any of it.

Maven is on Java 21, and Docker is available. I’ll add the Compose stack, the three apps, the connectivity test, CI, and the architecture notes — still no claim API.
