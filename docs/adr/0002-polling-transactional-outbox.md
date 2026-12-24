# 2. Polling transactional outbox

Status: Accepted

Date: 2026-12-25

## Context

A service can commit a claim change and then crash before it publishes the corresponding Kafka event. A publisher can also send the event and crash before it records that send.

## Decision

Each service writes its business row and an outbox row in one database transaction. A poller in that service reads unpublished rows with `FOR UPDATE SKIP LOCKED`, publishes them, and then sets `published_at`. Delivery is at-least-once. Consumers tolerate a duplicate publish.

## Consequences

The duplicate publish is part of the failure tests. Debezium is not added, so the stack stays at three services. Publish latency is the poll interval.
