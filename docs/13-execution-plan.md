# 13 — Execution plan and daily schedule

Written 2026-11-19. Turns `09-roadmap.md` into dated, daily work. The roadmap phases and requirement IDs stay the
source of truth; this file says **when** and **in what order**.

## 1. Where the project stands (audit, 2026-11-19)

| Area | Status |
|---|---|
| Product, requirements, architecture, domain, API, ADR 0001–0012, UI spec, mockup | Done — complete enough to build from |
| Git | `git init` done on `master`, **no commits**, no remote |
| Code | None (correct — waiting for "start phase 1") |
| Open questions (doc 12) | 4 open: trademark/domain, Spring Cloud train, Oracle ARM capacity, email provider |
| Machine checked in this session | Java **1.8** (need 21), Maven **3.8.5** (need 3.9+ or wrapper), Node 22 OK, **no** Docker, gh, k6, Stripe CLI, Terraform |

### Blocker 0 — which machine and which accounts

Doc 11 says: build on a **personal machine with personal accounts**, kept separate from employment. The machine
checked today has employer tooling and an employer-linked Claude account. If this is the work laptop, do phase 0
on the personal machine and use a personal GitHub/Claude account. Check your employment contract's IP clause
before publishing the repo. This matters for a CV project you want to own outright.

## 2. Recommended changes to the roadmap

Budget: about **19 h/week** (Mon–Fri 2 h evenings, Sat 5 h, Sun 4 h) × ~10.5 weeks ≈ **200 h**. The full scope
is larger than that, so the plan protects a CV-ready result early and keeps the rest as layers.

| # | Change | Why |
|---|---|---|
| 1 | **Ship "v1 live" at the end of week 4** (phases 0–3 + a manual deploy to the Oracle VM). Phase 7 keeps CD, observability, demo reset. | A live link by 20 Dec is worth more on a CV than a perfect plan. Deploying early finds ARM/VM/TLS problems while the stack is small. |
| 2 | **One React app** (`web/`) with routes `/book`, `/console`, `/scan`, plus a separate widget build target. Not four apps. | Same components, one build, one Pages project. Split later only if needed. |
| 3 | **Cut line per phase** (marked *Stretch* below). Stretch items move to a backlog if the week runs out — never push the schedule. | Phases 5 and 6 are each ~2 weeks of work squeezed into 1. |
| 4 | **Christmas week (21–27 Dec) is a buffer**, not a phase. | Realistic; absorbs overruns from weeks 1–4. |
| 5 | **No Redis availability cache in phase 1.** Plain indexed query first; add the cache in week 8 only if k6 misses NFR-3. | Avoids cache invalidation code before there is a measured need. |
| 6 | **Defer PAY-2 (Stripe Connect)** to stretch. Plain PaymentIntents in test mode first. | "S" priority; Connect onboarding adds a day without changing the architecture story. |

Default stretch/backlog list: PAY-2, TEN-3, TEN-5, TEN-6, NOT-2, NOT-4, RPT-4, OFF-7, AVL-7, AI-4, TKT-5, FS-6
(advanced), promo codes.

## 3. Architecture — what to settle before phase 1 code

The arc42 doc covers the system level. These code-level decisions are still missing. Each one becomes an ADR
(0013–0017) when you approve it.

### 3.1 Repository and module layout (proposed ADR-0013)

```
spotlock/
  pom.xml                  parent: Spring Boot BOM, Spring Cloud BOM, Testcontainers BOM, plugin config
  mvnw, .mvn/              Maven wrapper (fixes the Maven 3.8 problem on every machine)
  libs/events/             Java records for event payloads + JSON examples. No Spring, no logic.
  services/<name>/         one Spring Boot app per service
  web/                     one Vite React app + widget build
  infra/                   docker-compose.yml, keycloak/realm-spotlock.json, caddy/, grafana/, terraform/
  load-tests/              k6
```

Package layout inside each service (base package e.g. `dev.spotlock.booking`):

```
domain/            entities, value objects (Money, Capacity, TimeWindow), policies, port interfaces
application/       use cases (CreateHold, GenerateSlots, ...), @Transactional boundaries
adapter/in/web/    controllers, request/response DTOs, Problem Details advice
adapter/out/...    persistence (Spring Data repositories), messaging (outbox), stripe, email
config/            security, beans
```

Pragmatic rule: domain entities **may** carry `jakarta.persistence` annotations (no separate JPA mapping layer).
ArchUnit forbids `org.springframework..` and adapter packages inside `domain`. Saves one mapper per entity; a
separate persistence model can come later if an entity's DB shape and domain shape diverge.

### 3.2 Outbox relay (proposed ADR-0014)

Polling publisher, not Debezium: `@Scheduled` job every ~200 ms reads
`SELECT ... FROM outbox WHERE published_at IS NULL ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED`, sends to
Kafka, marks published. Safe with several instances, no extra infrastructure. Consumers dedupe with a
`processed_event(event_id)` table.

### 3.3 Background jobs (proposed ADR-0015)

Hold expiry, slot materialisation, waitlist offer expiry: `@Scheduled` + `FOR UPDATE SKIP LOCKED`. No ShedLock or
Quartz. Slots are **materialised** for a rolling 120-day horizon; a nightly job extends it.

### 3.4 Synchronous calls between services (proposed ADR-0016)

order-service validates a hold by calling booking-service REST (`GET /internal/holds/{id}`, client-credentials
JWT) at order creation. Everything after that is events. One sync call is simpler than keeping a hold replica.

### 3.5 Gateway flavour (proposed ADR-0017)

Reactive Spring Cloud Gateway (WebFlux): Redis rate limiter and SSE fan-out are built in. Services stay
Spring MVC with virtual threads.

### 3.6 Open questions — when to close them

| Question | Close on | How |
|---|---|---|
| Spring Cloud train for Boot 4.1 | Sun 22 Nov | start.spring.io compatibility table; pin in parent POM |
| Oracle ARM capacity | Sat 21 Nov | Create the A1.Flex VM now. If "out of capacity" for 3 days: try another region, or budget fallback (~$7–10/month VM) |
| Email provider for demo | Thu 17 Dec | Pick a provider with a free API tier; check current terms; adapter behind `EmailSender` |
| Trademark / domain "Spotlock" | Before v1 live (20 Dec) | EUIPO/USPTO/WIPO search; DuckDNS subdomain until then. Rename is cheap now, expensive later |

## 4. Working rhythm

- **Every session (start, 5 min):** read yesterday's "next step" line in `devlog.md` (git-ignored or committed —
  your choice). Open Claude Code with: *"Phase N, today: <task row>. Tests first."*
- **During:** one red → green → refactor loop per requirement ID. Commit message references the ID (`AVL-3`).
- **End (10 min):** commit, push, write one "next step" line. Stop mid-task on purpose if useful — easier start.
- **Sunday (last 30 min):** tick done rows, move unfinished rows to next week or backlog, tag the phase if done,
  optional short LinkedIn/devlog post (good for job search visibility).
- **Tracking:** daily tracker sheet (private, owner access): https://claude.ai/artifact/6Y7tDXGWC16GLZi7K6YpHw
  — one row per day from §5, status dropdown, "Today" and progress formulas, Backlog tab. Once the repo is
  public, optionally mirror phases as GitHub milestones and requirement IDs as issues.
- **Claude rule:** Claude does not write code for a phase until you say *"start phase N"* (see CLAUDE.md).

## 5. Daily schedule

Hours: weekday 2 h, Saturday 5 h, Sunday 4 h. "Done when" is the check that ends the day.

### Week 0 — Phase 0: Setup (Thu 19 – Sun 22 Nov)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Thu 19 Nov | Right machine, core tools | Resolve blocker 0. Update JDK 21 to the latest patch: `winget upgrade EclipseAdoptium.Temurin.21.JDK`, set `JAVA_HOME`. Install Docker Desktop (WSL 2 backend). | `java -version` shows 21.0.x (latest patch); `docker run hello-world` works |
| Fri 20 Nov | Remaining tools, repo public | `winget install Git.Git GitHub.cli` (only if missing). Other tools are installed just in time: IntelliJ on Mon 23 Nov, Stripe CLI on Thu 10 Dec, Node on Mon 14 Dec, k6 on Sat 16 Jan, Terraform on Mon 25 Jan. `gh auth login` (personal). Create public repo `spotlock`, first commit = docs, push. | Docs visible on GitHub |
| Sat 21 Nov | Accounts + VM | Stripe (test keys), Cloudflare, SonarQube Cloud, DuckDNS. Oracle Cloud: create A1.Flex ARM VM (4 OCPU / 24 GB), SSH key, open 80/443, budget alert. Branch protection on `main`, `dependabot.yml`. | SSH into VM works; keys stored in a password manager, not in the repo |
| Sun 22 Nov | Phase 1 ready | Close Spring Cloud train question. Pick base package. Re-read `04-domain-model`, ADR-0002, ADR-0006. Approve or change ADR-0013…0017 (§3). Weekly review. | Open questions 2–3 closed; you tell Claude *"start phase 1"* |

### Week 1 — Phase 1a: Foundation (Mon 23 – Sun 29 Nov)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 23 | Build skeleton | Parent POM with BOMs, Maven wrapper, modules `gateway`, `booking-service`, `libs/events`; failsafe for `*IT`. | `./mvnw verify` green |
| Tue 24 | Local infra | `infra/docker-compose.yml`: Postgres 17, Redis, Kafka (KRaft), Keycloak 26, Mailpit; profile `infra`; healthchecks. | `docker compose --profile infra up -d` all healthy |
| Wed 25 | Identity | Keycloak realm export: realm `spotlock`, SPA client (public, PKCE), service clients, roles, `tenant_id` attribute mapper, demo users. Import on start. | A token for the demo owner contains `tenant_id` and `OWNER` |
| Thu 26 | CI | GitHub Actions: build, unit, `*IT` with Testcontainers, Sonar, Trivy. | A PR shows green checks |
| Fri 27 | Security baseline | booking-service: resource server, roles in the filter chain, `TenantContext` from JWT, Problem Details advice. Tests: 403-before-400 (must-have #10), tenant only from JWT. | Web-slice tests green |
| Sat 28 | Tenants + venues | TEN-1, TEN-2, OFF-1: Flyway V1, RLS policies, CRUD. Tenant isolation IT at HTTP and RLS level (must-have #7). | Tenant B gets 404 on tenant A's venue; RLS blocks a raw query |
| Sun 29 | Offerings | OFF-2, OFF-3: `TIMED_ENTRY`, `CLASS`, price tiers with `Money`. Weekly review. | Offering CRUD + tests green |

### Week 2 — Phase 1b: Booking core (Mon 30 Nov – Sun 6 Dec)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 30 | Slot generation (domain) | OFF-4: recurrence → slots in venue zone. Pure unit tests first, DST in 3 zones (must-have #8). | DST tests green, no Spring involved |
| Tue 1 Dec | Schedules | `PUT /offerings/{id}/schedule`, exceptions OFF-5, 120-day materialisation job. | Changing a schedule regenerates future slots only |
| Wed 2 | Availability | AVL-1 public endpoint, plain indexed query. | Endpoint returns remaining capacity per slot |
| Thu 3 | Holds | AVL-2, AVL-3: conditional `UPDATE … WHERE sold + held + n <= capacity`, `Idempotency-Key`. Concurrency IT: 1,000 parallel requests, 50 spots (must-have #1). | Exactly 50 holds, every run |
| Fri 4 | Outbox | Outbox table + polling relay (ADR-0014), `hold.created` record in `libs/events`, Kafka IT. | Event on topic after commit; nothing on rollback |
| Sat 5 | Gateway + docs | Routes, JWT, CORS, Redis rate limit, correlation id. springdoc per service. ArchUnit rules. | `curl` through gateway works; ArchUnit green |
| Sun 6 | Phase 1 done | README + CLAUDE.md "Commands", update `05-api-and-events`, tag `v0.1.0`. Weekly review. | 09-roadmap phase 1 "Done when" met |

### Week 3 — Phase 2: Orders, payments, tickets (Mon 7 – Sun 13 Dec)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 7 | order-service skeleton | Copy security/Problem Details/outbox setup from booking (extract a shared lib only when the 3rd service needs it). Order state machine BKG-2, unit tests. | Illegal transitions rejected in tests |
| Tue 8 | Create order | BKG-1: `POST /public/orders` from hold, price snapshot, hold check via internal REST (ADR-0016). | Order `PENDING_PAYMENT` with snapshot prices |
| Wed 9 | Payment port | `PaymentGateway` port + Stripe adapter (test mode), idempotency key = order id, WireMock tests. PAY-3 free offerings skip payment. | Client secret returned; free order confirms directly |
| Thu 10 | Webhooks | PAY-1, PAY-6: signature check, processed-event table, `stripe listen` locally. Duplicate test (must-have #4). | Same webhook ×3 → one confirmation |
| Fri 11 | Saga forward + expiry | booking consumes `order.confirmed` → hold to sold (idempotent). AVL-4 hold expiry sweeper → `hold.expired` (must-have #3). | Expiry releases capacity exactly once |
| Sat 12 | Compensation + tickets | Payment after expiry → refund (must-have #5); `order.failed` → release. TKT-1 tickets with signed QR payload. PAY-4 covered. | Late-payment refund test green; QR signature verifies |
| Sun 13 | Phase 2 done | Cross-service saga IT (Testcontainers Kafka), AVL-5 limits, events doc, tag `v0.2.0`. Review. | Phase 2 "Done when" met |

*Stretch:* PAY-2 Stripe Connect.

### Week 4 — Phase 3: Apps + notifications → v1 live (Mon 14 – Sun 20 Dec)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 14 | Web skeleton | `web/`: Vite + React 19 + TS, Tailwind, shadcn/ui, TanStack Query, router; generate TS types from OpenAPI. | App runs, calls availability through gateway |
| Tue 15 | Pick + hold | Offering page → slot picker → hold with countdown. | Hold created from the UI |
| Wed 16 | Checkout | Stripe Elements (test card), guest checkout TEN-7, success page with QR. | Test card payment ends on the ticket page |
| Thu 17 | notification-service | Consume `order.confirmed` → `EmailSender` → Mailpit; ticket link TKT-2; `.ics` API-3; NOT-1 confirmation. Choose demo email provider. | Email with ticket + .ics in Mailpit |
| Fri 18 | Console | OIDC login (react-oidc-context), Today view RPT-1 (no AI yet), week schedule RPT-2. | Owner logs in and sees today's slots |
| Sat 19 | Bookings + widget + E2E | RPT-3 list/filter/cancel-stub/resend; widget web-component build API-2; Playwright E2E: book a class end to end. | E2E green in CI |
| Sun 20 | **v1 live** | Compose on Oracle VM (arm64 images), Caddy TLS on DuckDNS, web on Cloudflare Pages, manual deploy script. Tag `v0.3.0`. Put the link in your CV draft. | Public URL books a class with a test card |

### Week 5 — Buffer (Mon 21 – Sun 27 Dec)

| Day | Goal | Tasks |
|---|---|---|
| Mon 21 – Tue 22 | Catch up | Finish anything left from weeks 1–4 |
| Wed 23 | Show it | README screenshots, first C4 context/container diagram (Mermaid), CV bullet v1 |
| Thu 24 – Sat 26 | Off | — |
| Sun 27 | Prep phase 4 | Write down the cancellation-policy refund cases (boundary hours) as test names. Tell Claude *"start phase 4"* |

### Week 6 — Phase 4: Operations (Mon 28 Dec – Sun 3 Jan)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 28 | Cancellation policy | Refund calculation, boundary tests (must-have #9); customer cancel via signed link WL-1. | Boundary tests green |
| Tue 29 | Refunds + audit | Staff cancel + Stripe refund PAY-5; `order.cancelled` frees capacity; audit log PRV-3. | Cancel frees spot and refunds in test mode |
| Wed 30 | Waitlist | WL-2 join; WL-3 offers with 2 h expiry, move down, accept → hold. | Expired offer moves to next entry |
| Thu 31 | Emails | NOT-1 cancel/refund/offer emails; NOT-5 basic branding (name, colour, logo). | Emails render with tenant branding |
| Fri 1 Jan | Off | — | — |
| Sat 2 | Scanner | `/scan` PWA: BarcodeDetector + zxing fallback, TKT-3 check-ins, double scan → `ALREADY_USED` (must-have #6), TKT-4 offline manifest + sync. | Phone scans a ticket offline, syncs later |
| Sun 3 | Phase 4 done | RPT-5 walk-ins, WL-5 confirm-or-release; E2E cancel → waitlist refill; deploy; tag `v0.4.0`. | Phase 4 "Done when" met |

*Stretch:* NOT-2 in-app notifications, TEN-3 staff invites.

### Week 7 — Phase 5: ML, AI, MCP (Mon 4 – Sun 10 Jan)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 4 | ai-service skeleton | Consume booking/order events into a feature table; `PredictionPort`. | Features update from events |
| Tue 5 | Training data + model | Synthetic booking-history generator (also seeds the demo); Tribuo no-show model; eval with a fixed dataset, threshold test in CI. | Model metric test passes offline |
| Wed 6 | No-show risk | AI-1 endpoint with top reasons; risk badges in console; AI audit log AI-7. | Console shows risk; each output logged |
| Thu 7 | Suggestions | AI-2 demand suggestions; AI-3 waitlist ranking; AI-6 human click required. | Suggestion applied only by a manager click |
| Fri 8 | API tokens | API-4 / MCP-2: hashed, scoped, revocable tenant tokens. | Revoked token → 401 |
| Sat 9 | MCP + assistant | MCP-1 read-only tools; test in Claude Desktop (MCP-3). AI-5 BYOK assistant behind `AssistantPort`, 404 without key, WireMock test. | Claude Desktop answers "occupancy this week" from your local stack |
| Sun 10 | Phase 5 done | Deploy, record a short MCP demo clip, tag `v0.5.0`. | Phase 5 "Done when" met |

*Stretch:* TEN-5 plans/flags, TEN-6 usage events, NOT-4 webhooks, RPT-4 reports + CSV.

### Week 8 — Phase 6: Seated events + flash sale (Mon 11 – Sun 17 Jan)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 11 | Seat maps | `SEATED_EVENT`, sections/rows/seats/zones; OFF-8 minimal (grid generator or JSON import, no drag-and-drop editor). | Seated offering with a map exists |
| Tue 12 | Seat holds | Redis `SET NX` + TTL, DB confirm with optimistic locking; parallel test (must-have #2). | One seat never held twice under load |
| Wed 13 | Live map | AVL-6 SSE deltas via gateway; seat map UI with accessible list alternative (NFR-14). | Two browsers see each other's holds live |
| Thu 14 | Queue | waiting-room-service: Redis sorted set, FS-1, FS-2 (random before opening, FIFO after). | Positions assigned correctly in tests |
| Fri 15 | Admission | Admission scheduler, signed short-lived tokens, gateway check FS-3, queue page FS-4. | `POST holds` without token → 403 during sale |
| Sat 16 | Bots + k6 | FS-5 rate limits per IP/account (no ML); FS-6 basic counters. k6: concurrency, 200/s steady, spike. | k6 scripts run locally |
| Sun 17 | Phase 6 done | Run k6, reconciliation query (NFR-1), fix hot spots (add availability cache now if NFR-3 misses). Record numbers. Tag `v0.6.0`. | NFR-1..4 results written in README |

*Stretch:* OFF-7 resource hire, AVL-7 best available, AI-4 bot ML score, TKT-5 rotating QR.

### Week 9 — Phase 7: Production-grade demo (Mon 18 – Sun 24 Jan)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 18 | CD | Multi-arch images (arm64) to GHCR; SSH rolling deploy from Actions. | Merge to `main` deploys automatically |
| Tue 19 | Demo data | DEMO-1 Riverside Arts Centre seed, DEMO-2 one-click logins, DEMO-4 test card hints. | Visitor can try every role in 1 click |
| Wed 20 | Reset + backup | DEMO-3 nightly reset; Postgres backup to R2. | Reset and restore tested once |
| Thu 21 | Observability | Micrometer + OTel, Prometheus/Grafana/Loki/Tempo in Compose, trace across Kafka (NFR-13). | One booking visible as one trace across services |
| Fri 22 | Public dash + GDPR | DEMO-5 read-only Grafana; PRV-2 export/delete. | Export JSON + anonymised delete work |
| Sat 23 | Failover | 3 booking instances, kill one during k6, record video (NFR-5); zero-downtime deploy check. | 0 failed/double bookings in recording |
| Sun 24 | Phase 7 done | Cloudflare WAF rules, quick security pass, tag `v0.7.0`. | Phase 7 "Done when" met |

### Week 10 — Phase 8: Polish + AWS showcase (Mon 25 – Sun 31 Jan)

| Day | Goal | Tasks | Done when |
|---|---|---|---|
| Mon 25 | Terraform 1 | AWS budget alert $5 first. VPC, ECS Fargate, RDS, ElastiCache, ALB modules. Kafka as a container on ECS (MSK too costly for a showcase). | `terraform validate` clean |
| Tue 26 | Terraform 2 | Variables per env, `terraform plan` clean, cost estimate noted. | Plan reviewed, no surprises |
| Wed 27 | Docs | C4 diagrams, README rewrite: what, architecture, results (k6, failover), how to run. | README tells the story in 2 minutes |
| Thu 28 | Video | Script + record 3–5 min demo. | Video uploaded, linked in README |
| Fri 29 | CV | CV bullets (09-roadmap target), LinkedIn post, pin repo, tidy issues. | CV updated |
| Sat 30 | AWS showcase | `apply` → smoke test → screenshots/recording → `terraform destroy` **in the same session**. Check the console shows nothing left. | Zero AWS resources; evidence saved |
| Sun 31 | **v1.0.0** | Tag, retrospective, move backlog to issues, start applications. | Repo ready for recruiters |

**Buffer: Mon 1 – Sun 7 Feb 2027** for overruns. If unused, take stretch items in value order: RPT-4, NOT-4,
TEN-5/6, PAY-2, OFF-7.

## 6. Milestones at a glance

| Date | Milestone | What you can show |
|---|---|---|
| Sun 22 Nov | Setup done | Public repo with full spec |
| Sun 6 Dec | `v0.1.0` booking core | Concurrency test: 0 oversell |
| Sun 13 Dec | `v0.2.0` payments | Saga with Stripe, idempotent webhooks |
| **Sun 20 Dec** | **`v0.3.0` v1 live** | Public URL: book and pay a class — CV-ready |
| Sun 3 Jan | `v0.4.0` operations | Cancel → waitlist refill, offline scanner |
| Sun 10 Jan | `v0.5.0` AI | No-show model, MCP in Claude Desktop |
| Sun 17 Jan | `v0.6.0` scale | Seat maps, waiting room, k6 numbers |
| Sun 24 Jan | `v0.7.0` demo | CD, observability, failover video |
| Sun 31 Jan | `v1.0.0` | AWS showcase, video, CV bullets |

## 7. If you fall behind

1. Never move a milestone date first — move stretch items to the backlog first.
2. Behind by more than 1 week after week 4: drop phase 6 flash sale (keep seat maps) and phase 8 AWS apply
   (keep the Terraform code + `plan` output).
3. Minimum CV-worthy result = phases 0–3 live + phase 4 waitlist + phase 5 MCP. Everything else is a bonus.
