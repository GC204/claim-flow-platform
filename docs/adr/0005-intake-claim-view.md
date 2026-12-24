# 5. Intake claim view for the list and timeline

Status: Accepted

Date: 2026-12-25

## Context

The console needs a claim list and a timeline after payment works. Intake, adjudication, and payment keep separate databases, so no single SQL query can see submission, decision, and payment together.

## Decision

`claim-intake` keeps a `claim_view`. The claim submission writes the first row in the same transaction as the claim. Intake then consumes `claim.approved`, `claim.denied`, and `payment.completed`, and updates the view in the same transaction as its inbox row. `GET /claims` and `GET /claims/{id}/timeline` read that view. Dead-letter counts stay on the service that consumed the message, through `GET /ops/dead-letters`.

## Consequences

The list includes claims that are not decided yet. The view lags by one consumer poll. The console calls intake for claims and calls adjudication and payment only for dead-letter counts. A fourth query service is not introduced.
