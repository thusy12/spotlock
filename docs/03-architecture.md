# 03 — Architecture (arc42)

## 1. Introduction and goals

See [01-product-brief](01-product-brief.md) and [02-requirements](02-requirements.md).

### Quality goals (ranked)

| # | Goal | Scenario |
|---|---|---|
| 1 | Correct inventory | 1,000 parallel requests for 50 spots → exactly 50 holds |
| 2 | Spike tolerance | 50k visitors at on-sale → site stays up, fair admission |
| 3 | Tenant isolation & security | Tenant A can never read or change tenant B's data |
| 4 | Cost efficiency | Whole platform runs on one free VM; paid infra is config |
| 5 | Evolvability | New offering type or provider without touching core flows |

## 2. Constraints

Java 21 / Spring Boot 4.1, React 19, Docker; $0 dependencies (ADR-0004); solo part-time developer; demo on a free
VM (ADR-0011).

## 3. Context

```
  Customer (browser / widget)     Business staff (console, scanner)     Claude Desktop (MCP, owner's own account)
              │                                 │                                   │
              └──────────────────────────► Spotlock ◄───────────────────────────────┘
                                             │
        ┌──────────────┬──────────────┬──────┴───────┬───────────────┬────────────────┐
     Stripe (test)   Email provider   Keycloak    Calendar (.ics)   Claude API (BYOK,   Cloudflare
     payments,       (free tier /     identity                      optional)           (DNS, CDN, WAF)
     Connect         Mailpit)
```

## 4. Solution strategy

| Concern | Strategy | ADR |
|---|---|---|
| Structure | Microservices along bounded contexts: gateway + 5 services | 0001 |
| Integration | Kafka events via transactional outbox; REST for queries/commands | 0002 |
| Long flows | Choreographed saga: hold → payment → confirm/compensate | 0003 |
| Cost | Ports & adapters: free adapters now, paid later by config | 0004 |
| Isolation | Tenant from JWT + Postgres RLS | 0005 |
| Inventory | Conditional atomic updates (capacity) + Redis holds (seats) + DB confirm | 0006 |
| Spikes | Waiting room with signed admission tokens | 0007 |
| Load balancing | Cloudflare → Caddy → gateway → client-side LB; Kafka consumer groups | 0008 |
| AI | In-process ML (Tribuo) + optional BYOK Claude; strict guardrails | 0009 |
| Payments | Stripe Connect, test mode | 0010 |
| Deployment | Docker Compose on free VM + Cloudflare Pages; Terraform for AWS later | 0011 |
| Identity | Keycloak (OIDC/OAuth2, JWT) | 0012 |

## 5. Building blocks

```
 Widget / Customer app   Business console   Staff scanner (PWA)   MCP clients
            │                  │                  │                    │
            └────────── Cloudflare ──► Caddy (TLS, LB) ──► API Gateway ┘
                                                      │  JWT validation, routing, rate limits (Redis),
                                                      │  correlation id, admission-token check
      ┌────────────────┬─────────────────┬────────────┴───────┬─────────────────┬──────────────────┐
 booking-service   order-service   notification-service    ai-service     waiting-room-service
      │                 │                  │                     │                  │
      └──── outbox ─────┴───── Kafka ──────┴─────────────────────┴──────────────────┘
 Postgres (DB per service, RLS) · Redis (holds, cache, rate limits, queue) · S3-compatible storage (tickets)
```

| Service | Owns | Main responsibilities |
|---|---|---|
| **gateway** | — | Routing, JWT validation, rate limiting, CORS, admission-token check for flash sales, SSE fan-out of seat updates |
| **booking-service** | tenants, venues, resources, offerings, schedules, slots, holds, waitlist | Catalogue, slot generation, availability (read model), holds, capacity, waitlist offers |
| **order-service** | orders, payments, refunds, tickets, check-ins | Checkout saga, Stripe integration + webhooks, ticket issuing/validation, refunds per policy |
| **notification-service** | templates, notifications, webhook subscriptions | Email, in-app, webhooks (signed, retried), reminders |
| **ai-service** | predictions, AI audit log, MCP | No-show model, demand and waitlist suggestions, bot score, BYOK assistant, MCP server |
| **waiting-room-service** | queues, admission tokens | Queue positions, admission rate control, token signing |

Deliberately **not** separate (yet): tenant/identity management (Keycloak + booking-service), reporting (read
models inside services; separate analytics service when needed).

## 6. Runtime view

### 6.1 Book a class (happy path)

1. Customer opens widget → gateway → booking-service `GET availability` (Redis-cached read model).
2. `POST holds` → booking-service atomically reserves capacity
   (`UPDATE slot SET held = held + n WHERE id = ? AND sold + held + n <= capacity`) and stores the hold with expiry
   → outbox `hold.created`.
3. `POST orders` (from hold) → order-service creates order `PENDING_PAYMENT`, Stripe payment intent (idempotency key
   = order id).
4. Stripe webhook `payment_intent.succeeded` → order-service marks `CONFIRMED`, issues tickets → outbox
   `order.confirmed`.
5. booking-service consumes `order.confirmed` → converts hold to sold (idempotent).
6. notification-service consumes `order.confirmed` → email with tickets.
7. ai-service consumes events → updates features for predictions.

### 6.2 Failure / compensation

- Hold expires before payment → booking-service scheduler releases capacity → `hold.expired`; order-service
  cancels the intent; if a late payment succeeds → automatic refund + `order.failed`.
- Payment fails → `order.failed` → booking-service releases hold.
- Duplicate webhook or event → ignored via processed-event table / idempotency key.

### 6.3 Cancellation and waitlist refill

`order.cancelled` → booking-service frees capacity → if waitlist exists, creates offers for top entries
(optionally ML-ranked suggestion applied by manager) → `waitlist.offer.created` → notification-service emails →
customer accepts within 2 h → hold created → normal checkout. Unanswered → next entry.

### 6.4 Flash sale

Visitor → waiting-room-service assigns position (randomised before opening, FIFO after) → admission scheduler
issues signed tokens at the configured rate → gateway requires a valid token for `POST holds` on that sale → seat
holds in Redis (`SET NX` with TTL) → confirm in Postgres with optimistic locking → seat changes published to Kafka →
gateway pushes deltas over SSE.

## 7. Deployment view

### Now ($0)

```
Cloudflare (DNS, TLS, CDN, WAF, free) ──► Cloudflare Pages (React apps)
                                     └──► Oracle Cloud Always Free ARM VM (Docker Compose)
                                           Caddy ─► gateway ×2 ─► services (booking ×2–3, others ×1)
                                           Postgres · Redis · Kafka (KRaft) · Keycloak · MinIO or R2 · Grafana stack
GitHub Actions ─► build & test ─► images to GitHub Container Registry ─► SSH deploy (docker compose pull && up)
```

### Later (paid, by configuration)

AWS via Terraform (already in repo): ALB → ECS Fargate services (autoscaling) → RDS Postgres, ElastiCache, MSK or
Confluent, S3, CloudFront, SES; or Kubernetes. See [07-cost-and-deployment](07-cost-and-deployment.md).

## 8. Cross-cutting concepts

| Concept | Rule |
|---|---|
| Multi-tenancy | `tenant_id` column on all tenant data; from JWT only; RLS policies; 404 across tenants |
| Security | OIDC + PKCE (users), client credentials (service-to-service), tenant API tokens (MCP/API); roles enforced in filter chain before body validation |
| Idempotency | `Idempotency-Key` header on POSTs; processed-event table per consumer |
| Messaging | Outbox → Kafka; topics keyed by slot id (inventory) or tenant id; retry topics + DLT with replay |
| Money | `BigDecimal` + currency; rounding explicit; prices snapshotted on the order |
| Time | UTC instants in DB; venue IANA zone for generation/display; `Clock` injected for tests |
| Caching | Availability read model in Redis, invalidated by events; public pages cached at Cloudflare |
| Load balancing | See ADR-0008; services stateless; readiness probes; graceful shutdown |
| Observability | Micrometer + OpenTelemetry; trace context propagated through Kafka headers; JSON logs with correlation id |
| Errors | RFC 9457 Problem Details; stable error `type` URIs |
| Configuration | Environment variables; profiles `local`, `demo`, `aws` |
| AI | ADR-0009 guardrails; AI audit log |

## 9. Decisions

See [adr/](adr/).

## 10. Quality scenarios

| Scenario | Expected |
|---|---|
| Kill 1 of 3 booking-service instances during k6 load | 0 failed bookings (retries), Kafka rebalances, 0 double bookings |
| Stripe sends the same webhook 3 times | One confirmation, one email, one set of tickets |
| Email provider down for 10 min | Bookings continue; emails retried later |
| AI service down | Console hides AI suggestions; booking unaffected |
| 50k visitors at on-sale | Admission at configured rate; p95 of admitted checkouts < 300 ms |

## 11. Risks and technical debt

| Risk | Mitigation |
|---|---|
| Free VM reclaimed/unavailable | Compose makes moving to another VM a 30-min job; nightly backups to free object storage |
| Single-VM Kafka/Postgres not HA | Acceptable for demo; managed services when paid (ADR-0011) |
| Scope creep | MVP = timed entry + classes; seat maps and flash sale in phase 6 |
| Complexity of microservices for solo dev | Strict boundaries, shared event schemas only, contract tests |

## 12. Glossary

See [04-domain-model](04-domain-model.md#glossary).
