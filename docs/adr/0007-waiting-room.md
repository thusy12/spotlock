# ADR-0007: Waiting room for flash sales

- Status: Accepted
- Date: 2026-11-15

## Context
Popular on-sales create spikes far above normal capacity, and bots try to buy stock first.

## Decision
waiting-room-service assigns queue positions (randomised for arrivals before opening, first-come after) and issues
signed, short-lived admission tokens at a configured rate. The gateway requires a valid token to place holds for
that sale (signature check only, no database call). Rate limits, challenges and an ML bot score protect the queue.
Enabled per sale, so normal tenants are unaffected.

## Consequences
- \+ Protects the core; fair to fans; cheap.
- − Extra service and UX; token validation on the hot path must stay fast.
- A waiting room controls *how many* get in; load balancers (ADR-0008) spread *whoever* is in.
