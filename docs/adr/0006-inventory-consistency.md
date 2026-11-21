# ADR-0006: Inventory consistency without overselling

- Status: Accepted
- Date: 2026-11-15

## Context
The core promise is that a spot is never sold twice, including under thousands of concurrent requests.

## Decision
- **Capacity slots:** one conditional update reserves capacity — increase `held` only where
  `sold + held + n <= capacity`; zero affected rows → `409 Conflict`. No long-held locks.
- **Holds** have an expiry; a scheduler releases expired holds exactly once (status transition guarded).
- **Seated events:** Redis `SET NX` with TTL per seat for fast holds; confirmed in Postgres with a unique
  constraint on (slot, seat) and optimistic locking — Postgres is the source of truth.
- A reconciliation query runs after every load test and in a nightly job.

## Consequences
- \+ Scales with partitioning by slot; simple to reason about.
- − Two stores for seats require careful failure handling; Postgres always wins.
