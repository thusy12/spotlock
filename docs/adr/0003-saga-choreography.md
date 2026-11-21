# ADR-0003: Booking saga by choreography

- Status: Accepted
- Date: 2026-11-15

## Context
A booking spans booking-service (hold), order-service (payment, tickets) and notification-service. Payment
confirmation is asynchronous (webhooks) and holds expire.

## Decision
Choreography: services react to each other's events. Compensation rules:
- Hold expires before payment → cancel the payment intent.
- Payment succeeds after hold expiry → automatic refund, `order.failed`.
- Payment fails → release the hold.

All steps use idempotency keys.

## Consequences
- \+ No orchestration engine to run or pay for.
- − The flow is implicit; mitigated by explicit state machines (04-domain-model), correlation ids and tracing.
- Revisit with an orchestrator (e.g. Temporal) if flows gain many branches.
