# 3. Postgres unique keys are the payment lock

Status: Accepted

Date: 2026-12-25

## Context

Kafka can redeliver an event, and two different approval events can name the same claim. An idempotent producer does not define "one payment per claim" on its own. Redis can drop a key.

## Decision

`decisions.claim_id` and `payments.claim_id` are unique. The synthetic ledger reference `pay-{claimId}` is unique. Consumer inbox rows dedupe a replayed `eventId`. Redis caches the claim timeline for the console and is not on the payment path.

## Consequences

A lost Redis entry cannot cause a second payment. A second approval event id for a paid claim is a no-op. The duplicate-payment proof is a database assertion, not a Kafka transaction.
