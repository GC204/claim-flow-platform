# 6. Poison messages, transient retries, replay, and stale payments

Status: Accepted

Date: 2026-12-25

## Context

Some messages can never be processed, and some failures are worth retrying. A retry that gives up can leave a payment `PENDING` after the ledger post has already committed. A demo of that window has to be able to succeed on the next attempt.

## Decision

Validation runs before any business write. A poison message (bad JSON, the wrong envelope, an unsupported version, or an invalid money field) is diverted on the first failure. A transient failure (database, retryable ledger error, or the demo fault) is retried up to 5 times. On divert, the consumer stores the envelope in `dead_letters`, publishes it to that consumer's dead-letter topic, and commits the offset. `POST /ops/dead-letters/{id}/replay` republishes the same `eventId`. `POST /ops/payments/recover-stale` resumes `PENDING` payments through the same ledger post and conditional completion as a redelivery. The demo fault throws once after the ledger commit and then disarms.

## Consequences

A business denial is a normal `claim.denied` event, not a dead letter. Replay of a completed payment does not post the ledger again. Replay of a `PENDING` payment resumes it. Recovery and a live consumer can race; the conditional `PENDING` update and the unique ledger reference leave one payment and one ledger row.
