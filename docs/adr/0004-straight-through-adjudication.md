# 4. Straight-through adjudication

Status: Accepted

Date: 2026-12-25

## Context

A claim needs an approve or deny outcome before payment. A human adjuster step would add another event and a console action before the payment guarantee exists.

## Decision

Adjudication is straight-through. Rules in code evaluate a seeded synthetic policy and stop at the first failure: `POLICY_NOT_FOUND`, then `POLICY_LAPSED`, then `OVER_LIMIT`, then `BELOW_DEDUCTIBLE`. An approval's payable amount is the claimed amount minus the deductible. There is no manual approval event.

## Consequences

The console does not assign or approve claims. A later adjuster queue would be a new milestone with its own event and the same one-payment rule.
