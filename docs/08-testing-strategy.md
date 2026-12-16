# 08 — Testing strategy

## Approach: test-driven

For each requirement: write the failing test first (red), implement the minimum (green), refactor. Domain rules
are tested before any controller or database code exists. Commit messages and test names reference requirement
IDs where useful (e.g. `AVL-3`).

## Phase 2 release checks

Run `.\mvnw.cmd clean verify` from the repository root with Java 21 and Docker running.
The reactor packages booking before order runs `PaymentSagaIT`. Direct Failsafe goals can
pick up a stale booking JAR. The test runs that JAR in a separate JVM on a random loopback
port, with two PostgreSQL containers and one Kafka broker. It seeds a hold, stubs hold lookup
and Stripe intent creation, then submits the same capture twice to the payment handler.
It checks both outboxes and consumers through the resulting sale and signed tickets.
`StripeWebhookIT` covers webhook verification, replay and late refunds separately.

Check `TenantVenueIsolationIT` and `CheckoutOrderIT` for AVL-5. Confirm that concurrent holds
for the same customer cannot exceed the slot limit at checkout. Verify the release commit
on main before tagging `v0.2.0`.

## Test levels

| Level | Tools | What | Runs |
|---|---|---|---|
| Unit (domain) | JUnit 5, AssertJ | Invariants, state machines, policies, slot generation, pricing, refunds | `mvn test`, every commit |
| Unit (application) | Mockito | Services with ports mocked | `mvn test` |
| Web slice | `@WebMvcTest`, spring-security-test `jwt()` | Auth rules (401/403 before 400), validation, Problem Details, tenant claim | `mvn test` |
| Persistence | Testcontainers Postgres | Repositories, Flyway, RLS policies, conditional updates | `mvn verify` (`*IT`) |
| Messaging | Testcontainers Kafka | Outbox relay, idempotent consumers, retries/DLT | `mvn verify` |
| Integration (service) | `@SpringBootTest` + Testcontainers (Postgres, Redis, Kafka, Keycloak) | Full service behaviour | `mvn verify` |
| External APIs | WireMock, stripe-cli fixtures | Stripe webhooks (incl. duplicates), email provider, Claude (recorded) | `mvn verify` |
| Contracts | Pact | Event payloads and REST between services/frontends | CI |
| Architecture | ArchUnit | Domain has no Spring/infra deps; no cross-service imports; ports in domain, adapters outside | `mvn test` |
| Frontend | Vitest + React Testing Library | Components, booking flow state, accessibility (axe) | `npm test` |
| End-to-end | Playwright | Book class, pay (Stripe test), receive ticket, scan; waitlist refill | CI nightly / pre-release |
| Load | k6 | Concurrency + spike scenarios below | Manual + before releases |
| AI/ML evals | JUnit + fixed datasets | Model quality thresholds; assistant never performs actions | CI (no network) |

## Must-have tests (map to invariants in 04-domain-model)

1. Concurrent holds never exceed capacity (parallel threads against real Postgres).
2. Seat cannot be held twice (Redis + DB) under parallel requests.
3. Hold expiry releases capacity exactly once.
4. Duplicate Stripe webhook → one confirmation, one ticket set, one email.
5. Payment after hold expiry → automatic refund.
6. Ticket scanned twice → second `ALREADY_USED`.
7. Tenant A cannot read/modify tenant B data (HTTP + RLS level).
8. Slot generation across DST changes in several time zones.
9. Refund calculation per policy at boundary hours.
10. Unauthorized caller with invalid body gets 403, not 400.

## Load-test scenarios (k6)

| Scenario | Shape | Pass criteria |
|---|---|---|
| Steady | 200 bookings/s for 10 min | p95 < 300 ms, error rate < 0.1% |
| Contention | 1,000 VUs race for 50 spots | exactly 50 holds; 0 oversell (reconciliation SQL) |
| Spike | 50k visitors join waiting room in 2 min | admission at configured rate; queue API p95 < 200 ms |
| Failover | kill 1 of 3 booking instances mid-test | 0 failed bookings after retries; 0 oversell |

Results (graphs + numbers) go into the README.

## Coverage and gates

- ≥ 80% line coverage on domain packages (JaCoCo), reported to SonarQube Cloud.
- CI fails on: test failure, coverage drop on domain, critical Sonar issue, high/critical Trivy finding.

## Test data

Builders/fixtures per aggregate; Riverside Arts Centre seed set (01-product-brief) reused for E2E and demo.
`Clock` injected everywhere time matters.
