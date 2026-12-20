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

## Customer cancellation refunds (Phase 4 test plan)

Run `CancellationPolicyTest` in the order-service domain for the cutoff and rounding cases.
They cover must-have test 9, [WL-1](02-requirements.md#16-cancellations-and-waitlist-wl),
[PAY-5](02-requirements.md#14-checkout-orders-and-payments-bkg-pay)
and the [example cancellation policy](04-domain-model.md#cancellation-policy-model).
`CheckoutOrderIT` covers signed access and retries. `PaymentSagaIT` checks a custom 25% refund
through Kafka with a stubbed payment provider. A payment captured after a hold expires has a separate
compensation path in `StripeWebhookIT`.

### Cutoff cases

Use a confirmed order for two spots at LKR 4,500.00 each, with no fees or prior refunds.
The session starts on **2027-01-10 at 10:00:00 Asia/Colombo** (04:30:00 UTC).
Fix the cancellation clock at each time below. Read the rows in the order a customer
would encounter them as the session approaches.

**Cutoff rule.** At the exact deadline the customer still receives the higher
refund. Compare the cancellation instant with the session start minus 48 or 24 elapsed
hours. Resolve venue-local times with the venue's zone first. Do not round the time
remaining to whole hours or subtract calendar days.

| Test scenario | Cancellation in Asia/Colombo | Time remaining | Rate | Refund (LKR) |
| --- | --- | --- | ---: | ---: |
| `refundsFullAmountOneSecondBeforeFreeCutoff` | 2027-01-08 09:59:59 | 48:00:01 | 100% | 9000.00 |
| `refundsFullAmountAtFreeCutoff` | 2027-01-08 10:00:00 | 48:00:00 | 100% | 9000.00 |
| `refundsHalfOneSecondAfterFreeCutoff` | 2027-01-08 10:00:01 | 47:59:59 | 50% | 4500.00 |
| `refundsHalfOneSecondBeforePartialCutoff` | 2027-01-09 09:59:59 | 24:00:01 | 50% | 4500.00 |
| `refundsHalfAtPartialCutoff` | 2027-01-09 10:00:00 | 24:00:00 | 50% | 4500.00 |
| `refundsNothingOneSecondAfterPartialCutoff` | 2027-01-09 10:00:01 | 23:59:59 | 0% | 0.00 |

Assert the amount and currency together. Calculate from the amount actually paid on
the order, even if the offering price changes. The percentage applies to the whole
order. For fractional minor units, round once on the total.
A zero refund alone does not determine whether cancellation is permitted.

### Additional domain cases

Keep the same fixture unless a row overrides it. The example thresholds and percentage
belong to the offering policy.

| Test scenario | Input | Refund (LKR) |
| --- | --- | ---: |
| `usesConfiguredCutoffsAndPercentage` | Full until 72 h, 25% until 36 h, cancel exactly 36 h before start | 2250.00 |
| `refundsNothingForFreeBooking` | Paid LKR 0.00, cancel 60 h before start | 0.00 |
| `roundsOnlyAfterCombiningBothSpots` | Two spots at LKR 49.99 each, cancel 30 h before start, round the total once | 49.99 |
| `roundsHalfCentUpForLkr` | One spot at LKR 99.99, cancel 30 h before start, `HALF_UP` to two decimals | 50.00 |
| `usesElapsedHoursAcrossSpringForward` | Europe/Berlin, cancel 2027-03-26 10:00 CET for 2027-03-28 10:00 CEST (47 h) | 4500.00 |
| `usesElapsedHoursAcrossFallBack` | Europe/Berlin, cancel 2027-10-29 10:30 CEST for 2027-10-31 10:00 CET (48 h 30 min) | 9000.00 |

### Checks at the service boundary

- `rejectsInvalidCancellationLinkWithoutSideEffects` - An invalid signature or a token
  for another order leaves the booking unchanged and creates no refund.
- `replayingCancellationCannotRefundOrReleaseTwice` - For the 48 h case, submit the
  same cancellation twice. Expect one refund of LKR 9,000.00 (900,000 minor units) and exactly two
  spots released in total. Enforce domain invariant 6 even on retry.
- `skipsProviderWhenRefundIsZero` - A zero calculation creates no Stripe refund request.
  Keep Stripe out of the domain tests and use a stub for provider assertions.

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

## Synthetic no-show evaluation

Day 41 tests whether a model can rank missed bookings above attended bookings on
a repeatable example. It does not establish accuracy on a real business's guests.

| Data | Rows | Seed | Purpose |
|---|---:|---:|---|
| Training | 4,000 | 41001 | Generate booking history in memory |
| Held-out fixture | 600 | 41002 | Read the committed `no-show-v1.csv` unchanged |
| Demo | 100 | 41003 | Export sample data from the worker JAR |

The generator varies party size, checkout time and time until the session. It
draws a noisy outcome for each booking. The assumptions are fictional. The test
checks that training and evaluation share no identical input tuples. The fixture
has 234 no-shows. It was generated once with `SyntheticHistory.generate(41002, 600)`
and `writeCsv`. Keep the fixture fixed when changing the trainer.

The Tribuo linear classifier uses log loss, AdaGrad, 15 epochs and shuffle seed
41004. Only the three booking-time fields enter the model. Labels, check-ins,
cancellations and identifiers are excluded. The test scores the positive class
even when the predicted class is attendance. It trains twice and compares all
600 scores for reproducibility.

ROC AUC is the fraction of no-show and attendee pairs ranked in the correct order,
with half credit for ties. Ranking solely by lead time scored 0.755 on this fixture.
The CI floor is 0.78. A passing result says nothing about probability calibration
on real bookings. Use separate tenant histories and evaluate independently before
making any operational decisions. This task does not enable automatic actions.
