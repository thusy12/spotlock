# 07 — Cost and deployment

## Principle

**$0 now, paid by configuration later.** No paid service is required to build, test or demo. Every cost-bearing
capability is a port with a free adapter (ADR-0004). Pay only when a real customer or revenue needs it.

## Free-now / paid-later map

| Capability | Port / mechanism | Now ($0) | Later (paid) |
|---|---|---|---|
| AI text assistant | `AssistantPort` | Disabled or owner/tenant BYOK Claude key | Platform Claude key, only in paid plans |
| Predictions | `PredictionPort` | Tribuo in-process | Separate ML service / managed ML |
| Email | `EmailSender` | Mailpit (local), free email-API tier (demo) | Amazon SES / paid provider |
| SMS / WhatsApp | `MessageSender` | Logging adapter + in-app notices | Twilio / WhatsApp Business API |
| Payments | `PaymentGateway` | Stripe test mode | Stripe live + Connect payouts |
| Storage | S3 API | MinIO / Cloudflare R2 free tier | Amazon S3 |
| Database | JDBC + Flyway | Postgres container | RDS / Aurora |
| Events | Kafka client | Kafka container (KRaft) | MSK / Confluent |
| Cache | Redis client | Redis/Valkey container | ElastiCache |
| Identity | OIDC | Keycloak container | Keycloak cluster / managed IdP |
| Observability | OpenTelemetry | Self-hosted Grafana stack | Grafana Cloud / CloudWatch |
| Hosting | Docker images | Oracle Always Free VM | AWS ECS (Terraform in repo) / Kubernetes |
| Edge / LB | — | Cloudflare free + Caddy | AWS ALB + CloudFront / paid Cloudflare |

## Live demo setup ($0)

```
Visitor ─► Cloudflare (DNS, TLS, CDN, WAF, bot protection)
            ├─► Cloudflare Pages: web apps (customer, widget, console, scanner)
            └─► Oracle Always Free ARM VM (Docker Compose)
                 Caddy (TLS, LB) ─► gateway ×2 ─► booking ×2–3, order, notification, ai, waiting-room
                 Postgres · Redis · Kafka · Keycloak · MinIO/R2 · Prometheus · Grafana · Loki · Tempo
CI/CD: GitHub Actions ─► tests ─► images to GHCR ─► SSH deploy (compose pull + up, rolling)
Nightly: demo data reset · Postgres backup to free object storage
```

Demo extras: one-click demo logins, Stripe test card hint, public read-only Grafana dashboard, AI assistant shown
via recorded video or the owner's BYOK key with a strict daily cap.

## VM sizing

| Component | Approx. memory |
|---|---|
| 6 Java services (`-Xmx256m` each; more copies of booking/gateway for LB demo) | 2–3 GB |
| Keycloak | ~0.6 GB |
| Kafka (KRaft) | 0.6–1 GB |
| Postgres + Redis | ~0.4 GB |
| Caddy + observability stack | ~0.5–0.8 GB |
| **Total** | **~5–6 GB → use an 8 GB+ VM (Oracle free ARM allows up to 24 GB)** |

Local development: run only the services being worked on (Compose profiles). Optional GraalVM native images cut
memory per service substantially.

## Cost estimate (1 year: ~10 weeks build + ~10 months live)

| Plan | What | Total |
|---|---|---|
| **Zero (chosen)** | Oracle free VM, Cloudflare free, free subdomain, Stripe test, Tribuo ML, BYOK AI | **$0** (optional ~$5–15 if owner tests Claude with own key) |
| Budget fallback | Small paid 8 GB VM (~$7–10/month) + domain (~$12/year) | ~$100–170 |
| AWS always-on | ECS + RDS + ElastiCache + ALB | ~$100–150/month — not for now |

**One-off AWS showcase:** apply Terraform for a few hours using new-account credits, record the demo and
screenshots, then `terraform destroy`. Expected $0–5.

## Upgrade triggers

| Trigger | Upgrade | Rough cost |
|---|---|---|
| First real (non-demo) business | Own domain, managed Postgres backups | ~$5–15/month |
| VM CPU/RAM regularly > 70% | Bigger VM or split DB/Kafka to second VM | ~$10–30/month |
| Paying customer needs uptime SLA | AWS via existing Terraform (ECS, RDS, ALB) | ~$100–150/month |
| Customers want AI assistant | Enable platform Claude key for paid plans only | usage-based, covered by plan |
| Customers want SMS/WhatsApp | Enable Twilio adapter, charge per message | usage-based |
| Large on-sales | Edge waiting room, managed Kafka | per event |

## Cost safety rules

1. Budget alerts on day 1 for any account with a card (AWS Budgets $5, Anthropic spend limit).
2. Destroy AWS resources in the same session they are created; tag everything `project=spotlock`.
3. Rate limits + daily cap on any AI endpoint exposed in the demo; tests never call real AI.
4. Secrets only in `.env` (git-ignored) and GitHub Secrets.
5. Read free-tier terms before sign-up; Oracle may reclaim idle Always Free instances (pay-as-you-go upgrade keeps
   free resources free and avoids reclamation — verify current terms).
