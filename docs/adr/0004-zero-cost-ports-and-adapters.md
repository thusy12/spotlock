# ADR-0004: Zero cost now via ports and adapters

- Status: Accepted
- Date: 2026-11-15

## Context
The project must cost $0 to build, test and demo, yet be able to grow into a paid product without rewrites.

## Decision
Every cost-bearing capability is an interface (port) with a free adapter selected by configuration:

| Port | Free adapter now | Paid adapter later |
|---|---|---|
| `AssistantPort` | Disabled / BYOK Claude | Platform Claude key (paid plans) |
| `PredictionPort` | Tribuo in-process | ML service |
| `EmailSender` | Mailpit / free email tier | SES or paid provider |
| `MessageSender` | Logging adapter | Twilio / WhatsApp |
| `PaymentGateway` | Stripe test mode | Stripe live |
| Object storage (S3 API) | MinIO / Cloudflare R2 | Amazon S3 |

Infrastructure (Postgres, Redis, Kafka, Keycloak) is used through standard protocols, so managed services are a
configuration change. No paid dependency may be required by any test or by the demo.

## Consequences
- \+ $0 today; upgrade path is configuration plus Terraform.
- \+ Strong interview story about cost-aware architecture.
- − Some features (platform AI assistant, SMS) are limited in the free demo.
