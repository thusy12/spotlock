# 09 — Roadmap

8–10 weeks part-time. Each phase ends with something runnable and demo-able. Cost of every phase: **$0**.
Start a phase only when the owner says so.

| Phase | Weeks | Scope | Key requirements | Done when |
|---|---|---|---|---|
| **0. Setup** | 0 | New machine, accounts, repo on GitHub (public), branch protection, CI skeleton | — | `11-setup-new-machine.md` checklist complete |
| **1. Foundation + booking core** | 1–2 | Monorepo, Docker Compose (Postgres, Redis, Kafka, Keycloak, Mailpit), Keycloak realm with demo tenant/users, gateway, booking-service: tenants, venues, offerings (TIMED_ENTRY, CLASS), schedules → slots, availability, holds with expiry, outbox | TEN-1,2,4 · OFF-1..5 · AVL-1..5 · API-1 | Concurrency test proves no oversell; CI green; OpenAPI published |
| **2. Orders, payments, tickets** | 3 | order-service: checkout saga, Stripe test mode + webhooks, tickets with signed QR, idempotency, compensation | BKG-1,2 · PAY-1..4,6 · TKT-1 | Duplicate webhook test; late payment refund test |
| **3. Customer app + console basics** | 4 | React: widget, customer flow (pick slot → hold → pay → ticket), console Today/Schedule/Bookings; notification-service emails (Mailpit) | TEN-7 · TKT-2 · RPT-1..3 · API-2,3 · NOT-1 | Playwright E2E books a class end to end |
| **4. Operations** | 5 | Cancellations + refunds per policy, waitlist + offers, confirm-or-release reminders, staff scanner PWA (offline), walk-ins, audit log, in-app notifications | WL-1,2,3,5 · PAY-5 · TKT-3,4 · RPT-5 · NOT-2,5 · PRV-3 | Cancel → waitlist refill flow works end to end |
| **5. ML, AI and MCP** | 6 | ai-service: Tribuo no-show model, demand suggestions, waitlist ranking, AI audit log, BYOK assistant, MCP server; tenant plans/flags + usage events; webhooks | AI-1..3,5..7 · MCP-1..3 · TEN-5,6 · NOT-4 · API-4 · RPT-4 | MCP works from Claude Desktop; model metrics in CI |
| **6. Seated events + flash sale** | 7 | Seat maps, seat holds (Redis), SSE live map, waiting-room-service, admission tokens, bot checks, resource hire; k6 suite | OFF-7,8 · AVL-6,7 · FS-1..6 · AI-4 | k6 results meet 02-requirements NFR-1..4 |
| **7. Live demo** | 8 | Oracle VM + Caddy + Cloudflare Pages, CD pipeline, demo seed + logins + nightly reset, observability dashboards, GDPR export/delete | DEMO-1..5 · PRV-2 · NFR-5,13 | Public URL works; failover demo recorded |
| **8. Polish + AWS showcase** | 9–10 | Terraform for AWS (apply once, record, destroy), C4 diagrams, README with results, demo video, CV bullets | NFR-12 | Repo ready to share with recruiters |

## Definition of done (every phase)

- Requirements in scope have passing tests (written first).
- CI green: unit, integration, contract, Sonar gate, Trivy.
- Docs updated: API/events, ADRs for new decisions, README commands.
- Runs locally with one command.
- No paid dependency introduced.

## CV bullet (target, after phase 8)

"Built **Spotlock**, a multi-tenant booking platform (timed entry, classes, seated events) with Java 21 / Spring
Boot 4 microservices, Kafka sagas with transactional outbox, Keycloak OAuth2/JWT, Redis seat holds and a
flash-sale waiting room; React/TypeScript frontends; ML no-show prediction and an MCP server for AI assistants.
Load-tested to 200 bookings/s with zero double bookings and zero-downtime failover; delivered test-first with
Testcontainers and CI/CD on GitHub Actions; runs at $0 with Terraform-ready AWS deployment."
