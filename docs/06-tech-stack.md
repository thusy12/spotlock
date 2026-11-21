# 06 — Tech stack

Pinned majors as of Nov 2026; check Maven Central / npm for the latest patch versions when starting.
Everything listed is free to use. "Later" = paid replacement when the product needs it (ADR-0004).

## Backend

| Tool | Version | Purpose | Later |
|---|---|---|---|
| Java (Temurin) | 21 LTS (latest 21.0.x patch) | Language/runtime | — |
| Maven | 3.9+ | Build (multi-module) | — |
| Spring Boot | 4.1.x | Services | — |
| Spring Cloud Gateway | 2025.x/2026.x train matching Boot 4.1 | API gateway | — |
| Spring Cloud LoadBalancer | same train | Client-side load balancing | K8s/ECS service discovery |
| Spring Security OAuth2 Resource Server | with Boot | JWT validation, roles | — |
| Spring Data JPA + Hibernate 7 | with Boot | Persistence | — |
| Flyway | with Boot | DB migrations | — |
| Spring Kafka | with Boot | Events | — |
| Resilience4j | 2.x | Retry, circuit breaker, bulkhead | — |
| springdoc-openapi | 3.x | OpenAPI + Swagger UI | — |
| MapStruct (optional) | 1.6 | DTO mapping | — |
| Tribuo | 4.x | In-process ML (no-show, demand, bot risk) | Separate ML service / managed ML |
| Anthropic Java SDK | latest | BYOK assistant via `AssistantPort` | Platform key, metered by plan |
| MCP Java SDK / Spring AI MCP server | latest | MCP server in ai-service | — |
| Stripe Java SDK | latest | Payments (test mode) | Live mode |
| GraalVM native image (optional) | for Java 21 | Smaller memory footprint | — |

## Data and messaging

| Tool | Version | Purpose | Later |
|---|---|---|---|
| PostgreSQL | 17 | One DB per service on one server; RLS | Amazon RDS / Aurora |
| Redis or Valkey | 7/8 | Holds, availability cache, rate limits, queue | ElastiCache |
| Apache Kafka (KRaft) | 4.x | Event backbone | Amazon MSK / Confluent |
| MinIO (local) / Cloudflare R2 (demo) | latest | S3-compatible ticket/asset storage | Amazon S3 |
| Keycloak | 26.x | OIDC/OAuth2, users, roles, tenant claim | Keycloak cluster / managed IdP |

## Frontend

| Tool | Purpose |
|---|---|
| React 19 + TypeScript + Vite | Customer app, business console, scanner |
| TanStack Query, React Router | Data fetching, routing |
| Tailwind CSS + shadcn/ui | UI components (accessible) |
| react-oidc-context | OIDC login with PKCE |
| Web Components (Lit or React-to-WC) | Embeddable "Book now" widget |
| PWA (Workbox) + BarcodeDetector / zxing-js | Offline-capable QR scanner |
| react-i18next | Translations |
| Recharts (or similar) | Console charts |

## Testing

JUnit 5 · AssertJ · Mockito · Testcontainers 2.x (Postgres, Redis, Kafka, Keycloak) · WireMock (Stripe, email,
Claude) · Pact (event/API contracts) · ArchUnit · Spring Boot test slices · Vitest + React Testing Library ·
Playwright (E2E) · k6 (load) · stripe-cli (local webhooks). See [08-testing-strategy](08-testing-strategy.md).

## DevOps, infra, observability

| Tool | Purpose | Cost now |
|---|---|---|
| Docker + Docker Compose (profiles) | Local + demo runtime | $0 |
| Caddy | Reverse proxy, TLS (Let's Encrypt), load balancing | $0 |
| GitHub + GitHub Actions | Repo, CI/CD (public repo) | $0 |
| GitHub Container Registry | Images (public) | $0 |
| SonarQube Cloud, Trivy, Dependabot, CodeQL | Quality and security scans | $0 (public) |
| Terraform (or OpenTofu) | AWS infrastructure as code (written, applied only for the one-off showcase) | $0 |
| Oracle Cloud Always Free ARM VM | Live demo backend | $0 |
| Cloudflare (DNS, CDN, WAF) + Pages | Edge + frontend hosting | $0 |
| Micrometer, OpenTelemetry, Prometheus, Grafana, Tempo, Loki | Metrics, traces, logs | $0 (self-hosted) |
| Mailpit | Fake SMTP inbox locally | $0 |

## Docs

arc42 (this folder) · C4 diagrams (Structurizr DSL or Mermaid) · ADRs (`docs/adr`) · OpenAPI per service.
