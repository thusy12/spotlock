# Architecture decision records

| ADR | Decision |
|---|---|
| [0001](0001-service-boundaries.md) | Microservices along bounded contexts (gateway + 5 services) |
| [0002](0002-kafka-and-outbox.md) | Kafka with transactional outbox |
| [0003](0003-saga-choreography.md) | Booking saga by choreography |
| [0004](0004-zero-cost-ports-and-adapters.md) | Zero cost now via ports and adapters |
| [0005](0005-multi-tenancy.md) | Multi-tenancy via JWT claim + row-level security |
| [0006](0006-inventory-consistency.md) | Inventory consistency without overselling |
| [0007](0007-waiting-room.md) | Waiting room for flash sales |
| [0008](0008-load-balancing.md) | Load balancing at several layers |
| [0009](0009-ai-and-ml.md) | AI and ML approach with guardrails |
| [0010](0010-payments-stripe.md) | Stripe Connect in test mode |
| [0011](0011-deployment.md) | Free VM now, AWS via Terraform later |
| [0012](0012-identity-keycloak.md) | Identity with Keycloak |

New ADRs: copy the format (Context, Decision, Consequences), next number, status `Proposed` until agreed.
