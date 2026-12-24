# 1. Three services and a database per service

Status: Accepted

Date: 2026-12-25

## Context

The platform has to show that a crashed service and a duplicate event still pay a claim only once. The stack is Java 21, Spring Boot, Kafka, Postgres, Redis, and Angular.

## Decision

Three backend services each own a Postgres database: `claim-intake`, `claim-adjudication`, and `claim-payment`. Kafka is the only path between them. The Angular console is not a fourth service and does not connect to the databases.

## Consequences

Payment can be stopped and restarted without sharing tables with intake or adjudication. A claim list cannot be a SQL join across services. The console reads HTTP APIs.
