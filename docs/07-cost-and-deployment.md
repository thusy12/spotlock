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

## Guest demo deployment

Use a dedicated Ubuntu ARM64 VM with Docker Engine, Compose v2 supporting `!reset`, Buildx,
Python 3, curl and OpenSSL. Verify the VM's SSH host key before connecting. The SSH user
needs non-interactive sudo for Docker. Keep the existing local Compose stack separate.

### Phase 5 local rehearsal

Start the local services with the instructions in the [README](../README.md#ask-claude-about-bookings).
Use a synthetic business with sessions this week. Give the bridge a business key
with only `sessions:read` through `SPOTLOCK_MCP_KEY`. With the gateway on port 8080
(or `SPOTLOCK_MCP_PORT`), run the following from the repository root.

```powershell
.\mvnw.cmd -pl services/ai-service -am verify
python infra/demo-mcp.py --local
```

The local check reads the current business week without changing bookings or keys.
It verifies session tool discovery and the occupancy calculation. Zero capacity
means there are no sessions to demonstrate. Select a populated week or schedule
demo sessions before recording. Keep credentials, tenant identifiers and customer
information out of the frame.

For a short clip, show the console's sold spots and total capacity for the same
week. In Claude Desktop ask "What is our occupancy this week? Use Spotlock and
show the sold spots, capacity and percentage." Approve the occupancy read and
compare the answer with the console. A successful bridge test alone leaves the
Desktop acceptance check open.

Before tagging `v0.5.0`, verify the release commit in CI, including the model
metric and the Sonar gate, review the [Phase 5 requirements](09-roadmap.md),
check the deployed features and confirm that the recording shows a working tool.

The MCP smoke check covers reporting access and key revocation. For the rest
of the Phase 5 checklist, open **Bookings > Reports and usage**. Check the
active key limit and webhook access on FREE and PRO (TEN-5), compare UTC usage
to issued tickets and AI audit rows (TEN-6), and compare the weekly CSV with
the on-screen offering totals (RPT-4). For NOT-4, use an approved test receiver
and verify the signature, retry and replay behavior described in
[webhook setup](05-api-and-events.md#webhooks-to-tenants). The public guest
deployment intentionally leaves outbound webhook credentials unset.

### Private rehearsal

From the repository root in PowerShell, with Java 21, Docker and Node 24 available, run

```powershell
.\mvnw.cmd clean verify
# Continue only after BUILD SUCCESS.
npm.cmd ci --prefix web
.\infra\deploy-demo.ps1 -SshTarget ubuntu@<vm>
ssh ubuntu@<vm> 'cd spotlock-demo && python3 infra/demo-smoke.py'
```

The upload checks SHA-256 before installing each JAR under `~/spotlock-demo`. Use
`-ConfigOnly` to reuse matching remote JARs. The first run generates private credentials
in the VM's `.env`. The upload includes booking, order, notification, gateway and AI
JARs. The VM creates `spotlock_ai` if missing, including on earlier PostgreSQL volumes. Preserve this file
and the volumes across deployments. The seed adds two weeks of slots once and leaves
existing bookings alone. Each smoke run reserves one free Studio Tour spot and checks for
a confirmed ticket with a QR payload. Mailpit captures demo mail internally.

The VM automatically runs `python3 infra/demo-mcp.py --vm` after seeding.
The guest realm has no owner login, so the check provisions a temporary
`sessions:read` fixture directly in the dedicated Demo Studio database.
It verifies the available tools and occupancy through the loopback gateway,
revokes the key even if the check fails, then expects HTTP 401 on reuse.
No provider key is configured. Caddy keeps MCP and assistant routes private.

### Public rehearsal

1. Point a [DuckDNS](https://www.duckdns.org/) hostname at the VM's public IPv4 address.
   Allow inbound TCP 80 and 443 to Caddy in Oracle networking. Keep SSH restricted.
   The gateway binds to VM loopback on 18080. Other service ports stay inside Compose.
2. Create a [Cloudflare Pages Direct Upload project](https://developers.cloudflare.com/pages/get-started/direct-upload/)
   with production branch `main`. Sign in on the deployment workstation with
   `npx.cmd --yes wrangler@4.175.0 login --scopes account:read user:read pages:write`.
3. For a free-only preview, set just `API_HOST` and `PAGES_HOST` in the VM's `.env`.
   Use `-Mode free` instead of `-Mode public` and pass `-FreeOnly` to the Pages script.
   This disables Stripe in the order service and hides paid activities in the guest UI.
   For paid testing, follow the remaining Stripe steps.
4. In the [Stripe sandbox](https://docs.stripe.com/webhooks), register
   `https://<api-host>/webhooks/stripe` for `payment_intent.succeeded` and
   `payment_intent.payment_failed`. Use only sandbox credentials. Edit the VM's
   `~/spotlock-demo/.env` privately. Keep the generated entries and add one line each
   for `API_HOST` and `PAGES_HOST` (bare hostnames without a scheme or slash),
   `SPOTLOCK_STRIPE_TEST_KEY` and `SPOTLOCK_STRIPE_WEBHOOK_SECRET`. Set
   `VITE_STRIPE_PUBLISHABLE_KEY` to the matching public test key in the local shell.
   Never put the secret key or webhook signing secret in the web build.
5. Run the following from the same verified checkout. Omit `-Publish` to test and build
   the guest site in `web/target/pages` without uploading.

```powershell
.\infra\deploy-demo.ps1 -SshTarget ubuntu@<vm> -ConfigOnly -Mode public
.\infra\deploy-pages.ps1 -ApiHost <api-host> -Project <pages-project> -Publish
```

Open the production Pages URL. Check the free tour and a paid class with a
[Stripe test card](https://docs.stripe.com/testing). Confirm webhook delivery and a QR
ticket that survives refresh. Verify that the public API returns 404 for Swagger and
owner routes. The guest build hides the console. Keycloak runs in development mode
inside the demo network. Use synthetic data only. To take the API offline, run
`ssh ubuntu@<vm> 'cd spotlock-demo && bash infra/demo-vm.sh private'`. This stops Caddy
and leaves the databases and the static Pages deployment in place.
