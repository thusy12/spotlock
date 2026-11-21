# ADR-0008: Load balancing at several layers

- Status: Accepted
- Date: 2026-11-15

## Context
Services run as multiple stateless instances for scale and resilience, but paid cloud load balancers are not
affordable now.

## Decision

| Layer | Now ($0) | Later |
|---|---|---|
| Edge | Cloudflare free (DNS, TLS, CDN, WAF) | Same or CloudFront |
| Entry | Caddy reverse proxy, active health checks across gateway instances | AWS ALB |
| Service-to-service | Spring Cloud LoadBalancer + Docker DNS across replicas | ECS service discovery / Kubernetes Services |
| Events | Kafka consumer groups | Same on managed Kafka |
| Database | Single Postgres | Read replicas + PgBouncer |

Services are stateless (JWT; holds and rate limits in Redis), expose readiness probes and shut down gracefully.
Live seat updates: every gateway instance subscribes to seat events and pushes to its own SSE clients, so no sticky
sessions are needed.

## Consequences
- \+ Real load balancing demonstrable at $0 (kill an instance under load, show zero errors).
- − Caddy and client-side LB need configuration a managed ALB would hide.
