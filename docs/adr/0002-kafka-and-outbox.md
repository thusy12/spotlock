# ADR-0002: Kafka with transactional outbox

- Status: Accepted
- Date: 2026-11-15

## Context
Services must react to each other's state changes reliably. Publishing to a broker after a database commit can
lose events if the process crashes between the two.

## Decision
Apache Kafka (KRaft mode) for domain events. Each service writes events to an outbox table in the same transaction
as its state change; a relay publishes them. Consumers are idempotent via a processed-event table. Failures go to
retry topics, then a dead-letter topic with a replay tool. Topics are keyed by slot id (inventory) or tenant id.

## Consequences
- \+ No lost or phantom events; replayable history; partitions scale consumers.
- − Extra table and relay per service; eventual consistency in read models.
- Alternative SNS/SQS rejected: Kafka is common in Java job descriptions and supports replay.
