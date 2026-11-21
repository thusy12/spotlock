# 02 — Requirements

Priorities: **M** must (MVP), **S** should, **C** could, **W** won't (now). Phase numbers refer to
[09-roadmap.md](09-roadmap.md). IDs are stable; reference them in commits, tests and ADRs.

## 1. Functional requirements

### 1.1 Tenants, users and access (TEN)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| TEN-1 | A business can sign up and becomes a tenant with name, slug (used in URLs), country, currency, IANA time zone | M | 1 |
| TEN-2 | Roles per tenant: `OWNER`, `MANAGER`, `STAFF`; customers have role `CUSTOMER` (global account, books with any tenant) | M | 1 |
| TEN-3 | Owner can invite staff by email and assign roles | S | 4 |
| TEN-4 | Every API call is scoped to the tenant in the JWT `tenant_id` claim (staff) or to the tenant of the resource being booked (customers) | M | 1 |
| TEN-5 | Tenant has a plan (`FREE`, `PRO`) with limits and feature flags (e.g. staff seats, AI, waiting room) enforced by the platform | S | 5 |
| TEN-6 | Usage events (bookings, tickets, AI calls) recorded per tenant per month for future billing | S | 5 |
| TEN-7 | Customers can book as guest (email only) or with an account | M | 3 |

### 1.2 Venues, resources and offerings (OFF)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| OFF-1 | Tenant manages venues (name, address, time zone) and resources (room, staff member, asset) | M | 1 |
| OFF-2 | Offering types: `TIMED_ENTRY`, `CLASS`, `SEATED_EVENT`, `RESOURCE_HIRE` (`APPOINTMENT` later) | M (first two), S (others) | 1–6 |
| OFF-3 | Offering fields: name, description, type, venue, duration, capacity or seat map, price tiers, max per order, cancellation policy, booking window (opens/closes), visibility (draft/published) | M | 1 |
| OFF-4 | Recurring schedules generate slots (e.g. every 30 min 10:00–17:00 Tue–Sun; weekly Wed 18:00) in the venue time zone, DST-safe | M | 1 |
| OFF-5 | One-off slots and exceptions (blackout dates, cancelled session, changed capacity) | M | 1 |
| OFF-6 | Price tiers per offering (adult/child, zone A/B/C), currency of tenant; promo codes | M (tiers), C (promo) | 2 / later |
| OFF-7 | Resource hire uses blocks with min/max duration and buffer time between bookings | S | 6 |
| OFF-8 | Seat map editor: sections, rows, seats, price zone per seat, accessible seats | S | 6 |

### 1.3 Availability and holds (AVL)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| AVL-1 | Public availability per offering and date range: slots with remaining capacity (or seat states) | M | 1 |
| AVL-2 | A customer can place a **hold** on N spots (or specific seats) of a slot; hold expires after a configurable time (default 8 min) | M | 1 |
| AVL-3 | The sum of confirmed bookings + active holds never exceeds capacity; a seat is never held or sold twice | M | 1 |
| AVL-4 | Expired holds release capacity automatically; availability updates within 2 s | M | 2 |
| AVL-5 | Max quantity per order and per customer per slot enforced | M | 2 |
| AVL-6 | Live seat-map updates pushed to browsers (SSE) | S | 6 |
| AVL-7 | "Best available" seat allocation for N seats together | C | 6 |

### 1.4 Checkout, orders and payments (BKG, PAY)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| BKG-1 | Checkout from a hold: customer details (name, email, optional phone), quantity/tier summary, total incl. fees | M | 2 |
| BKG-2 | Order states: `PENDING_PAYMENT → CONFIRMED`, or `PENDING_PAYMENT → EXPIRED/FAILED`; `CONFIRMED → CANCELLED/REFUNDED` | M | 2 |
| PAY-1 | Card payment via Stripe (test mode in the demo) using a payment intent; payment confirmed by webhook | M | 2 |
| PAY-2 | Funds route to the tenant's connected account (Stripe Connect, test mode); platform fee recorded | S | 2 |
| PAY-3 | Free offerings skip payment | M | 2 |
| PAY-4 | No charge without a ticket, no ticket without a charge: saga with compensation; idempotency keys on every step | M | 2 |
| PAY-5 | Refunds per cancellation policy (full/partial/none), initiated by staff or by customer within policy | M | 4 |
| PAY-6 | Duplicate webhook deliveries are ignored (idempotent) | M | 2 |

### 1.5 Tickets and check-in (TKT)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| TKT-1 | Each admitted person gets a ticket with a unique, signed QR payload | M | 2 |
| TKT-2 | Ticket delivered by email (PDF or link) and viewable in "My bookings"; add-to-calendar (.ics) | M | 3 |
| TKT-3 | Staff scanner (PWA) validates a ticket: `VALID`, `ALREADY_USED` (with time and door), `WRONG_EVENT`, `INVALID` | M | 4 |
| TKT-4 | Scanner works offline for a session (downloaded ticket list) and syncs later; conflicts resolved by first scan | S | 4 |
| TKT-5 | Rotating QR (time-based) to defeat screenshots for seated events | C | 6 |
| TKT-6 | Ticket transfer to another person by email | C | later |

### 1.6 Cancellations and waitlist (WL)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| WL-1 | Customer can cancel within policy from the booking link; staff can cancel any booking | M | 4 |
| WL-2 | Customers can join a waitlist for a full slot (quantity, contact channel) | M | 4 |
| WL-3 | When capacity frees up, the next waitlisted people receive an offer that expires (default 2 h); unanswered offers move down the list | M | 4 |
| WL-4 | Waitlist order: first-come by default; optional ML ranking (show-up likelihood, flexibility) as a suggestion the manager can apply | S | 5 |
| WL-5 | Confirm-or-release reminders before a session: one-tap "release" frees the spot | S | 4 |

### 1.7 Notifications (NOT)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| NOT-1 | Email: booking confirmation with ticket, cancellation, refund, waitlist offer, reminder | M | 3–4 |
| NOT-2 | In-app notifications for staff (new booking, cancellation, waitlist filled) | S | 4 |
| NOT-3 | SMS/WhatsApp via `MessageSender` port; free setup uses a logging adapter | C | later |
| NOT-4 | Webhooks to tenant-configured URLs for booking events, HMAC-signed, retried with backoff | S | 5 |
| NOT-5 | All templates support tenant branding (name, logo, colour) and language (EN first; i18n-ready) | S | 4 |

### 1.8 Flash sale and waiting room (FS)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FS-1 | Manager enables a waiting room per offering/sale with: opening time, admission rate (people/min), max tickets per person | S | 6 |
| FS-2 | Visitors before/at opening get a queue position (randomised for people who arrived before opening, then first-come) | S | 6 |
| FS-3 | Admitted visitors receive a signed, short-lived admission token required to place holds | S | 6 |
| FS-4 | Queue page shows position, estimated wait; survives refresh (token in cookie/local storage) | S | 6 |
| FS-5 | Bot protection: rate limits per IP/device/account, challenge for suspicious clients, ML risk score | S | 6 |
| FS-6 | Live dashboard: people waiting, admitted, sold, bots blocked | S | 6 |

### 1.9 Business console and reporting (RPT)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| RPT-1 | Today view: bookings today, occupancy, no-show risk count, waitlist count, today's schedule with fill bars | M | 3 |
| RPT-2 | Week schedule view across offerings | M | 3 |
| RPT-3 | Bookings list: search, filter (date, offering, status), cancel, resend ticket | M | 3 |
| RPT-4 | Reports: occupancy and revenue by offering/period, no-show rate, refill rate; CSV export | S | 5 |
| RPT-5 | Walk-in booking by staff (cash or card-present marked as paid offline) | S | 4 |

### 1.10 AI and ML (AI)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| AI-1 | No-show risk score per booking from history (Tribuo model, in-process, free); shown with top reasons | S | 5 |
| AI-2 | Demand suggestion: flag offerings that sell out early with long waitlists and propose an extra session | S | 5 |
| AI-3 | Waitlist ranking suggestion (WL-4) | S | 5 |
| AI-4 | Bot risk score in the waiting room (FS-5) | C | 6 |
| AI-5 | Natural-language assistant (draft messages, explain stats) via `AssistantPort`; works only when a Claude API key is configured by the owner/tenant (BYOK); disabled otherwise | C | 5 |
| AI-6 | AI never performs money or booking-changing actions; suggestions require a human click | M | 5 |
| AI-7 | Every AI/ML output logged with model/version, inputs hash, output and the human decision | S | 5 |

### 1.11 MCP server (MCP)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| MCP-1 | MCP server exposes read-only, tenant-scoped tools: `occupancy`, `list_sessions`, `session_details`, `waitlist`, `no_show_risks`, `sales_summary` | S | 5 |
| MCP-2 | Authenticated with a tenant API token (scoped, revocable) | S | 5 |
| MCP-3 | Usable from Claude Desktop / Claude Code with the user's own Claude subscription — costs Spotlock nothing | S | 5 |

### 1.12 Public API and integrations (API)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| API-1 | Versioned REST API (`/api/v1`) documented with OpenAPI | M | 1 |
| API-2 | Embeddable booking widget (web component) configured by tenant slug + offering | M | 3 |
| API-3 | Calendar export (.ics) per booking; Google/Microsoft calendar sync | M (.ics), C (sync) | 3 / later |
| API-4 | Tenant API tokens for server-to-server access | S | 5 |

### 1.13 Privacy and compliance (PRV)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| PRV-1 | Collect minimal personal data (name, email, optional phone) | M | 1 |
| PRV-2 | Customer can export and delete their personal data; bookings kept anonymised for tenant reporting | S | 7 |
| PRV-3 | Audit log of staff actions (cancel, refund, capacity change) | S | 4 |
| PRV-4 | Consent for marketing is separate and off by default | S | 3 |

### 1.14 Demo mode (DEMO)

| ID | Requirement | Pri | Phase |
|---|---|---|---|
| DEMO-1 | Seed data for the Riverside Arts Centre scenario (01-product-brief) | M | 7 |
| DEMO-2 | One-click demo logins: owner, staff, customer | M | 7 |
| DEMO-3 | Nightly reset of demo tenant data | M | 7 |
| DEMO-4 | Stripe test card hints on checkout | M | 7 |
| DEMO-5 | Public read-only Grafana dashboard | S | 7 |

## 2. Key user stories with acceptance criteria

**US-1 Hold never oversells (AVL-2, AVL-3)**
- Given a slot with capacity 12 and 10 confirmed spots, when two customers simultaneously request holds of 2 spots
  each, then exactly one hold succeeds and the other receives `409 Conflict` with remaining capacity 0.
- Given 1,000 concurrent hold requests for 1 spot on a slot with 50 free, then exactly 50 succeed (load test).

**US-2 Hold expiry (AVL-4)**
- Given a hold created at T, when not converted by T+8 min, then capacity is released, the hold becomes `EXPIRED`,
  and public availability reflects it within 2 s.

**US-3 Pay and get a ticket (BKG-1, PAY-1, PAY-4, TKT-1)**
- Given an active hold, when payment succeeds (webhook), then the order becomes `CONFIRMED`, the hold is consumed,
  one ticket per person is issued, and a confirmation email is queued — each exactly once even if the webhook is
  delivered 3 times.
- Given payment fails or the hold expires first, then no ticket exists and any captured payment is refunded
  automatically.

**US-4 Cancel and refill (WL-1, WL-3, PAY-5)**
- Given a confirmed booking of 2 spots inside the free-cancellation window, when the customer cancels, then a full
  refund is issued, 2 spots are freed, and the top waitlisted entries receive offers that expire in 2 h.
- When an offer expires unanswered, the next entry receives it.

**US-5 Door check-in (TKT-3)**
- Given a valid ticket, first scan → `VALID`; second scan → `ALREADY_USED` showing first scan time and door.
- A ticket for another slot → `WRONG_EVENT`; a tampered payload → `INVALID`.

**US-6 Tenant isolation (TEN-4)**
- Given staff of tenant A, when requesting any resource of tenant B by id, then `404 Not Found`.

**US-7 Flash sale (FS-1..FS-4)**
- Given a sale opening at 10:00 with admission 200/min and 5,000 visitors queued, then at most 200 admission tokens
  are issued per minute, holds without a valid token are rejected (`403`), and refreshing the queue page keeps the
  position.

**US-8 Time zones (OFF-4)**
- Given a venue in `Europe/Berlin` with a 10:00 daily slot, then the slot is 10:00 local time on both sides of the
  DST change (stored as different UTC instants).

## 3. Non-functional requirements

| ID | Category | Requirement / target |
|---|---|---|
| NFR-1 | Correctness | 0 double bookings under load; verified by a reconciliation query after every load test |
| NFR-2 | Performance | Steady load 200 bookings/s, p95 < 300 ms for hold and checkout APIs (demo hardware) |
| NFR-3 | Performance | Availability read p95 < 50 ms (cached) |
| NFR-4 | Spike | 50,000 visitors in waiting room; 1,000 checkouts/min admitted without errors |
| NFR-5 | Availability | Demo target 99% monthly; zero-downtime deploys (rolling, graceful shutdown) |
| NFR-6 | Resilience | Failure of email, payment provider or AI never blocks unrelated flows; circuit breakers + retries + dead-letter topics |
| NFR-7 | Security | OIDC Authorization Code + PKCE for users; JWT validation in every service; least-privilege roles; OWASP ASVS L1 baseline; dependency and container scanning in CI |
| NFR-8 | Privacy | Personal data minimised; encryption in transit (TLS) and at rest where provider supports it; GDPR export/delete |
| NFR-9 | Multi-tenancy | Tenant isolation enforced in app + Postgres RLS; tested |
| NFR-10 | Scalability | Stateless services, horizontal scaling behind load balancers; Kafka partitioned by slot/tenant |
| NFR-11 | Cost | $0 to build, test and run the live demo; no paid dependency required (ADR-0004) |
| NFR-12 | Portability | Same Docker images run locally, on a free VM and on AWS; config via environment variables |
| NFR-13 | Observability | Metrics, traces (incl. across Kafka) and structured logs with correlation id; health/readiness endpoints |
| NFR-14 | Accessibility | WCAG 2.2 AA for customer flows: keyboard, contrast, labels, screen-reader friendly seat map alternative |
| NFR-15 | Internationalisation | All UI text externalised; currency, date and time formatted per locale and venue time zone |
| NFR-16 | Maintainability | TDD; ≥ 80% line coverage on domain modules; ArchUnit rules; ADRs for decisions |
| NFR-17 | Usability | A customer completes a booking in ≤ 60 s and ≤ 4 steps on a phone |
| NFR-18 | Data retention | Holds purged after 30 days; demo data reset nightly; logs kept 14 days on the demo |

## 4. Constraints

- Solo developer, part-time, 8–10 weeks.
- $0 budget now; paid upgrades only when a real customer or revenue needs them (07-cost-and-deployment).
- Java/Spring backend, React frontend (owner's chosen stack for CV value).
- Work happens on a personal machine and personal accounts only.

## 5. Out of scope (now)

Native mobile apps · resale marketplace · dynamic pricing · multi-region deployment · marketing campaigns ·
accounting integrations · real SMS/WhatsApp sending · real money in the demo.
