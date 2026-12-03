# CLAUDE.md — Spotlock

Context for AI coding assistants (Claude Code) working in this repository. Read this first, then `docs/`.

## What this project is

Spotlock: a multi-tenant booking engine for anything with limited capacity at a time (seat maps, timed entry,
classes, appointments, resource hire), with a flash-sale waiting room, waitlists, QR tickets and AI/ML features.
Full product description: `docs/01-product-brief.md`. Requirements: `docs/02-requirements.md`.

## Why it exists (owner's goals)

- Portfolio/CV project for software engineering job applications (Germany and global market).
- Learn and demonstrate: Java, Spring Boot microservices, Kafka, OAuth2/JWT, React, MCP, AI/ML, TDD, CI/CD, AWS.
- Must run at **$0** now, with a live demo. Must be able to scale to paid infrastructure later without rewrites.
- Finish in roughly 8–10 weeks of part-time work.

## How the owner wants to work

- **Plan before building.** Do not scaffold or write code for a phase until the owner says to start it.
  Settle design questions first; propose, then wait for a go.
- Explain decisions briefly; record significant ones as ADRs in `docs/adr/`.
- Keep scope tight: build the minimum that satisfies the phase's requirements; no speculative features.
- Commit only when asked.

## Hard rules

1. **$0 dependencies only.** No paid service may be required to build, test or run the demo.
   Every cost-bearing capability sits behind a port (interface) with a free adapter now; paid adapters later
   (ADR-0004). Examples: `AssistantPort`, `PredictionPort`, `EmailSender`, `MessageSender`, `PaymentGateway`.
2. **Never sell a spot twice.** Inventory changes use atomic conditional updates / Redis holds (ADR-0006).
   Any change to booking logic needs a concurrency test.
3. **Tenant isolation.** Tenant id comes only from the validated JWT claim `tenant_id`, never from request input.
   Every query filters by tenant; Postgres row-level security as defence in depth. Another tenant's id → 404.
4. **Money** is `BigDecimal` + ISO 4217 currency code. Never `double`. Store minor units or scale 2 explicitly.
5. **Time**: store instants in UTC (`timestamptz`); every venue has an IANA time zone; slot generation and
   display use the venue zone (DST-safe). Never use the server's default zone.
6. **Idempotency**: all state-changing public endpoints accept `Idempotency-Key`; Kafka consumers are idempotent.
7. **Events** are published only via the transactional outbox (ADR-0002).
8. **Errors**: RFC 9457 Problem Details everywhere.
9. **AI guardrails**: AI suggests, rules and humans decide. AI never refunds, cancels or charges. MCP tools are
   read-only and tenant-scoped. Claude features work only with a key the tenant/owner provides (BYOK) in the
   free setup. Tests never call real AI APIs.
10. **Secrets** never committed. `.env` (git-ignored) locally, GitHub Secrets in CI.
11. **Authorization before validation**: enforce roles in the security filter chain so unauthorized callers get
    403, not a 400 that leaks validation details (lesson from a previous prototype).

## Tech stack (pinned majors)

Java 21 · Spring Boot 4.1.x · Spring Cloud Gateway · Spring Security OAuth2 Resource Server · Spring Data JPA ·
Flyway · Spring Kafka · Resilience4j · springdoc-openapi 3.x · PostgreSQL 17 · Redis 7/8 or Valkey · Apache Kafka
(KRaft) · Keycloak 26 · React 19 + TypeScript + Vite · TanStack Query · Tailwind + shadcn/ui · Tribuo (ML) ·
Anthropic Java SDK (BYOK) · MCP Java SDK · Testcontainers 2.x · JUnit 5 · k6 · Docker Compose · GitHub Actions ·
Terraform. Details and reasons: `docs/06-tech-stack.md`. Check Maven Central for current patch versions.

## Spring Boot 4 notes (learned in an earlier prototype)

- Starters were renamed/split: `spring-boot-starter-webmvc`, `spring-boot-starter-flyway`,
  `spring-boot-starter-security-oauth2-resource-server`, test starters such as
  `spring-boot-starter-webmvc-test`, `spring-boot-starter-security-test`.
- `@WebMvcTest` / `@AutoConfigureMockMvc` live in `org.springframework.boot.webmvc.test.autoconfigure`.
- Testcontainers 2.x artifacts: `testcontainers-postgresql`, `testcontainers-junit-jupiter`;
  class `org.testcontainers.postgresql.PostgreSQLContainer`; use `@ServiceConnection`.
- Name integration tests `*IT` and add `maven-failsafe-plugin` so they run in `mvn verify`;
  `@Testcontainers(disabledWithoutDocker = true)` lets unit tests run on machines without Docker.
- Use `org.springframework.data.web.PagedModel` for paged JSON responses.

## Repository layout (target)

```
spotlock/
  services/            gateway, booking-service, order-service, notification-service, ai-service, waiting-room-service
  libs/events/         shared event schemas only (no shared business logic)
  web/                 React apps: widget, customer, console, scanner
  infra/               docker-compose.yml, keycloak realm, caddy, grafana, terraform/
  load-tests/          k6 scripts
  docs/                product, requirements, architecture, ADRs
  .github/workflows/   CI/CD
```

## Commands

Run from the repository root on Windows with Java 21 and Docker Desktop.

| Goal | PowerShell command |
|---|---|
| Start the infrastructure | `docker compose --env-file .env -f infra/docker-compose.yml --profile infra up -d --wait` |
| Check infrastructure health | `docker compose --env-file .env -f infra/docker-compose.yml --profile infra ps` |
| Build and run all tests | `.\mvnw.cmd verify` |
| Verify booking and the shared events module | `.\mvnw.cmd -pl services/booking-service -am verify` |
| Verify the gateway alone | `.\mvnw.cmd -pl services/gateway verify` |

See [README.md](README.md#run-the-booking-api-through-the-gateway) for local
service startup and the Swagger UI URL. Linux CI uses `./mvnw verify`.

## Definition of done (every feature)

Tests written first and passing (unit + integration where relevant) · tenant isolation covered · Problem Details
for errors · OpenAPI updated · events documented in `docs/05-api-and-events.md` · ADR if a significant decision ·
README/commands updated · CI green.
