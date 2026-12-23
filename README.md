# Spotlock

**Every spot, booked once.**

Spotlock lets people reserve a place in a class or timed session, pay and receive a signed QR ticket.
A temporary hold protects the selected spots while the guest checks out. If the hold expires,
the spots become available again.

[Try the live demo](https://spotlock-thusy12.pages.dev) | [Browse v0.4.0](https://github.com/thusy12/spotlock/tree/v0.4.0) | [Run locally](#run-the-local-supporting-services) | [Architecture](#architecture)

## Try a booking

1. Choose **Studio Tour** for a free ticket or **Clay & Wheel** to try a [Stripe sandbox card](https://docs.stripe.com/testing).
2. Select a date, time and quantity. Choose **Reserve** to hold the spots for up to eight minutes.
3. Enter fictional guest details. Confirm the free booking or complete the sandbox payment.
4. Wait for the ticket, then refresh the same tab. The ticket stays accessible there for 24 hours.

Use test cards only. Mailpit captures confirmation emails internally. The public demo is guest-only.
The [local owner console](#open-the-owner-console) supports daily and weekly schedules, booking search and confirmation resends.

![Clay and Wheel calendar with a morning session selected and available spots for each time](docs/images/calendar.png)

| Studio Tour checkout | Confirmed ticket |
| --- | --- |
| ![Guest checkout with the hold timer and a free ticket selected](docs/images/checkout.png) | ![Studio Tour confirmation with the order ID and QR code hidden for privacy](docs/images/ticket.png) |

## Architecture

### C4 system context

```mermaid
C4Context
    Person(guest, "Guest", "Books a place and retrieves a ticket")
    Person(owner, "Owner", "Reviews bookings in the local console")
    System(spotlock, "Spotlock", "Manages availability, checkout and tickets")
    System_Ext(stripe, "Stripe sandbox", "Processes test payments")
    Rel(guest, spotlock, "Reserves spots")
    Rel(owner, spotlock, "Manages bookings")
    Rel(spotlock, stripe, "Payments")
    UpdateRelStyle(guest, spotlock, $offsetX="-95")
    UpdateRelStyle(owner, spotlock, $offsetX="55", $offsetY="-5")
    UpdateRelStyle(spotlock, stripe, $offsetX="-27", $offsetY="-24")
    UpdateLayoutConfig($c4ShapeInRow="2")
```

### C4 container view

The React app runs in the browser. Cloudflare Pages serves the public build. Caddy terminates
HTTPS on the Oracle ARM64 VM and forwards guest requests and Stripe webhooks to the gateway.
The backend runs on Java 21 and Spring Boot. Local development uses the gateway directly.

```mermaid
flowchart TB
    web["React + TypeScript<br/>Guest calendar and owner console"]
    auth["Keycloak<br/>Owner sign-in"]
    stripe["Stripe sandbox"]
    web -->|Owner login| auth
    web -->|HTTP API| gateway
    stripe -->|Signed webhooks| gateway
    gateway["Spring Cloud Gateway"] -->|Rate limits| redis[("Redis")]
    gateway -->|Availability and holds| booking["Booking service"]
    gateway -->|Checkout and tickets| orders["Order service"]
    orders -->|Check hold| booking
    booking --> bookingdb[("PostgreSQL<br/>Bookings")]
    orders --> orderdb[("PostgreSQL<br/>Orders")]
    booking <-->|Hold and order events| kafka["Kafka"]
    orders <-->|Order and hold events| kafka
    kafka -->|Confirmations| notify["Notification service"]
    orders -->|Payments and refunds| stripe
    notify -->|SMTP| mail["Mailpit"]
    classDef service fill:#115e59,color:#ffffff,stroke:#134e4a
    classDef storage fill:#e6f4f1,color:#134e4a,stroke:#0f766e
    class gateway,booking,orders,notify service
    class bookingdb,orderdb,kafka,redis storage
```

**When does a payment become a ticket?** The order service verifies the Stripe webhook and
publishes the order result through its transactional outbox. The booking service converts
an active hold into sold spots. Only then does the order service issue signed tickets.
If payment arrives too late, Spotlock requests a refund and leaves the released spots available.

The notification service fetches delivery details from the internal order API. This keeps the guest's
email address and private ticket link out of Kafka.

See the [architecture notes](docs/03-architecture.md), [event contracts](docs/05-api-and-events.md)
and [deployment guide](docs/07-cost-and-deployment.md#guest-demo-deployment).

## Load test results

Measured with k6 on the free 4-core ARM demo server on 23 December 2026.

| Test | Result | p95 |
|---|---|---:|
| 200 holds per second for 10 minutes | 120,001 holds, no errors | 11.2 ms |
| 200 availability reads per second | 12,001 reads, 0 errors | 6.0 ms |
| 50,000 visitors joining a queue in 2 minutes | 50,001 joins, 0 errors | 4.6 ms |
| 1,000 guests racing for 50 spots | Exactly 50 holds | 2.0 s |

A [reconciliation query](load-tests/reconcile.sql) found no oversold spots after any run. Checkout
was not load tested. See the [method, limits and full results](load-tests/README.md).

## Run the local supporting services

Create a `.env` file in the repository root and set `POSTGRES_PASSWORD`, `KEYCLOAK_ADMIN_PASSWORD`, and `SPOTLOCK_DEMO_PASSWORD` to your own local passwords. Start Docker Desktop, then run these commands from the repository root in PowerShell.

```powershell
docker compose --env-file .env -f infra/docker-compose.yml --profile infra up -d --wait
docker compose --env-file .env -f infra/docker-compose.yml --profile infra ps
```

All five services should report `healthy`. Published ports are bound to the local machine.

| Service | Address on your machine | What it does |
|---|---|---|
| PostgreSQL | `localhost:15432` | Stores bookings. Database `spotlock_booking`, user `spotlock`, password from `POSTGRES_PASSWORD`. |
| Redis | `localhost:6379` | Stores gateway rate-limit counters. |
| Kafka | `localhost:9092` | Carries events between services. Other Compose containers use `kafka:29092`. |
| Keycloak | http://localhost:8081 | Local admin console. Sign in with `admin` and the password from `KEYCLOAK_ADMIN_PASSWORD`. The Spotlock realm contains the local demo logins below. |
| Mailpit | http://localhost:8025 | Shows test email. Use SMTP port `1025` to send mail to it. |

To inspect a startup error, run `docker compose --env-file .env -f infra/docker-compose.yml --profile infra logs --tail 80`.
To stop the stack and keep its named volumes, run `docker compose --env-file .env -f infra/docker-compose.yml --profile infra down`.

### Sign in as a local demo user

Open http://localhost:8081/realms/spotlock/account/ and choose Sign in.
Use `demo-owner`, `demo-manager`, `demo-staff`, or `demo-customer` with password
from `SPOTLOCK_DEMO_PASSWORD` in `.env`. These accounts are for local development.

Keycloak reads `infra/keycloak/spotlock-realm.json` when the Compose container
starts with an empty Spotlock realm. To pick up changes to the Compose file, run
`docker compose --env-file .env -f infra/docker-compose.yml --profile infra up -d --wait keycloak`.
Keycloak skips startup import when the realm already exists.

### Open the owner console

After loading [Demo Studio](web/README.md), run the following once from the
repository root with Keycloak and PostgreSQL running.

```powershell
.\infra\link-demo-owner.ps1
```

The script registers an administrator-managed tenant_id attribute in the local
Spotlock realm and links demo-owner to the seeded business. It refuses to
replace a different business assignment. Sign out and back in after setup so
Keycloak issues a fresh token.

With the web app, booking service and gateway running, open
[Owner console](http://localhost:5173/console) and choose **Sign in with Keycloak**.
Use demo-owner and the local demo password described above. Check Today and Week
against the business calendar. Weeks start on Monday in the business timezone.
Spots booked counts seats sold, not orders. Occupancy divides sold spots by
capacity, excluding cancelled sessions. Holds are shown separately.

## Run the booking API through the gateway

Start the supporting services above, then build the JARs from the repository root.

```powershell
.\mvnw.cmd -DskipTests package
```

In one PowerShell window, load the local database password into the environment and start the booking service.

```powershell
$env:POSTGRES_PASSWORD = (
    Get-Content .env | Where-Object { $_ -match '^POSTGRES_PASSWORD=' } | Select-Object -First 1
) -replace '^POSTGRES_PASSWORD=', ''
java -jar services/booking-service/target/booking-service-0.1.0-SNAPSHOT.jar
```

In a second PowerShell window, start the gateway.

```powershell
java -jar services/gateway/target/gateway-0.1.0-SNAPSHOT.jar
```

Open http://localhost:8080/swagger-ui.html for the booking API documentation.
Try a public route with an existing business slug, such as
`curl.exe -i http://localhost:8080/public/demo-studio/offerings`.
A request to `http://localhost:8080/venues` requires a Keycloak access token.
Responses include `X-Correlation-Id` so you can identify a request.

The gateway defaults to http://localhost:5173 for browser access. Set
`SPOTLOCK_GATEWAY_ALLOWED_ORIGINS` to a comma-separated list for other local origins.
Redis limits requests per authenticated user or direct peer address for anonymous requests.
The defaults are 20 requests per second and a burst of 40.

## Try the flash-sale queue

Start Redis and Keycloak. Use the same dedicated `SPOTLOCK_ADMISSION_SECRET`
for the booking service, gateway and waiting room. Generate it once per
local environment and load it in all three terminals before starting the
services. This PowerShell command appends a key only if one is missing.

```powershell
if (-not (Select-String -Quiet -Path .env -Pattern '^SPOTLOCK_ADMISSION_SECRET=')) {
  $bytes = New-Object byte[] 32
  $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
  try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
  Add-Content -Path .env -Value ("SPOTLOCK_ADMISSION_SECRET=" + [Convert]::ToBase64String($bytes))
}
$env:SPOTLOCK_ADMISSION_SECRET = ((Select-String -Path .env -Pattern '^SPOTLOCK_ADMISSION_SECRET=').Line -split '=', 2)[1]
```

Run the updated booking service and gateway, then start the waiting room on port 8086.

```powershell
.\mvnw.cmd -pl services/waiting-room-service -am package -DskipTests
java -jar services/waiting-room-service/target/waiting-room-service-0.1.0-SNAPSHOT.jar
```

Set `$token` to a local owner or manager access token and `$offeringId` to an
offering belonging to that business. Create a sale opening in one minute.

```powershell
$api = 'http://localhost:8080'
$headers = @{ Authorization = "Bearer $token"; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
$body = @{ offeringId = $offeringId; opensAt = [DateTime]::UtcNow.AddMinutes(1).ToString('o'); admissionRatePerMinute = 200; maxPerPerson = 2 } | ConvertTo-Json
$sale = Invoke-RestMethod -Method Post -Uri "$api/sales" -Headers $headers -ContentType 'application/json' -Body $body
$queue = "$api/public/sales/$($sale.id)/queue"
$guest = @{ 'Idempotency-Key' = [guid]::NewGuid().ToString() }
$entry = Invoke-RestMethod -Method Post -Uri $queue -Headers $guest
Invoke-RestMethod -Uri "$queue/$($entry.visitorId)"
```

Use a new guest key for each visitor. Reusing a key recovers the same entry.
Open the offering in the guest calendar and choose **Join queue**. Refreshing
recovers the same place in that browser. When admitted, the guest has five
minutes to create one hold, then the usual checkout timer applies. To end
the sale early, send `DELETE /sales/{saleId}` as the manager.

## Run the order service locally

Start the supporting services above and create the order database once per local PostgreSQL volume.

```powershell
docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec postgres psql -U spotlock -d postgres -c 'CREATE DATABASE spotlock_order;'
```

Load `POSTGRES_PASSWORD` into the PowerShell environment as shown for the booking service. In Keycloak, copy the `order-service` client secret from its Credentials tab into the local `SPOTLOCK_ORDER_CLIENT_SECRET` environment variable. For an existing realm, add an Audience mapper to the client's dedicated scope with included client audience `booking-service` and enable it for access tokens. A fresh realm import already includes this mapper. Keep the secret out of Git.

Set `SPOTLOCK_TICKET_SIGNING_KEY` in the order-service environment before startup. Generate a random
secret of at least 32 bytes and save it securely. Use the same key after restarts and across replicas.
Changing it invalidates existing ticket signatures. Keep it separate from Stripe secrets and out of Git.
For local development, this PowerShell snippet generates a new key for the current session if absent.

```powershell
if (-not $env:SPOTLOCK_TICKET_SIGNING_KEY) {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $rng.Dispose()
    $env:SPOTLOCK_TICKET_SIGNING_KEY = [Convert]::ToBase64String($bytes)
}
```

Start booking so it applies its latest migration, then run the order service from the repository root.

```powershell
java -jar services/order-service/target/order-service-0.1.0-SNAPSHOT.jar
```

With the gateway running, send checkout requests to `POST http://localhost:8080/public/orders`. Use the ID from a successful hold response and select tier names from that offering. The selected quantities must add up to the held quantity.

```json
{
  "holdId": "00000000-0000-4000-8000-000000000001",
  "customer": {"name": "Demo Customer", "email": "customer@example.com"},
  "tiers": [{"name": "Standard", "quantity": 1}]
}
```

Replace the example ID with your active hold ID. Before starting order-service, set `SPOTLOCK_STRIPE_TEST_KEY` locally to your Stripe sandbox secret key. Keep it out of Git. Paid checkout returns a `PENDING_PAYMENT` order and a Stripe `clientSecret`. A zero-total order returns `CONFIRMED` and needs no Stripe configuration. The response contains the price snapshot, subtotal, fees and total. Fees are currently zero.

### Confirm a Stripe test payment locally

Run `stripe listen --events payment_intent.succeeded,payment_intent.payment_failed --forward-to http://localhost:8083/webhooks/stripe`.
Set `SPOTLOCK_STRIPE_WEBHOOK_SECRET` in the order-service environment to the signing secret printed by
that listener, then start the service. Keep the listener open. Complete the actual checkout PaymentIntent
in test mode before the hold expires. A generic Stripe fixture has no matching order.

The endpoint verifies the raw request signature and a five-minute timestamp window. A matching order ID,
PaymentIntent, currency and received amount are required. Successful deliveries and retries return 204.
The event ID and order update commit together. A matching late capture queues a test refund and returns 204.
Kafka delivers the confirmation to booking. When booking confirms conversion, order-service stores
one signed QR payload per person. A failed payment releases the active hold. If expiry wins, no tickets
are issued. A refund worker retries unavailable requests and checks pending refunds by Stripe ID.
Only a successful refund changes the order to REFUNDED. Test refunds require a sandbox key with refund access.

## Test booking emails

Start Mailpit and Kafka with the local infrastructure. Build the repository with
`./mvnw clean verify` before starting the services. Generate a shared notification
key once in PowerShell. Use the same `SPOTLOCK_NOTIFICATION_SECRET` for booking-service,
order-service and notification-service. Restart any of these services already running without
the key. For IntelliJ, set the same value in all three run configurations. The order service also needs the settings described above.

```powershell
$key = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($key)
$env:SPOTLOCK_NOTIFICATION_SECRET = [Convert]::ToBase64String($key)
```

After starting the order service, run the notification JAR in a shell that
inherits the same key. To avoid Windows file locks, copy the built JAR first.

```powershell
$jar = 'notification-service-0.1.0-SNAPSHOT.jar'
Copy-Item "services/notification-service/target/$jar" $env:TEMP
java -jar "$env:TEMP\$jar"
```

Book a free Studio Tour using [the browser instructions](web/README.md).
Open [Mailpit](http://localhost:8025), follow the private 24-hour ticket link in
a new browser profile, and open booking.ics. Compare the time in your calendar
with the slot in the booking timezone. The attachment uses UTC.

The notification consumer reads `order.confirmed` from Kafka. Only the internal
order API returns the address and ticket token. It requires the shared key and
a matching tenant and order. Keep this API off the public gateway. The consumer
skips older orders missing session times and records delivery after SMTP accepts
the message. A crash between SMTP acceptance and acknowledgement can cause a
duplicate email. Use Mailpit locally so no mail leaves your machine.

### Preview cancellations, refunds and waitlist offers

With Mailpit running, use this optional test from the repository root to send three synthetic
examples to `day37@example.test` on loopback SMTP. It needs no database or payment credentials.

```powershell
.\mvnw.cmd -pl services/notification-service -am test "-Dtest=MailpitPreview" "-Dsurefire.failIfNoSpecifiedTests=false"
```

Open [Mailpit](http://localhost:8025) and search for `to:day37@example.test`. Check the
HTML and plain text. The example logo URL and invitation IDs are placeholders. To test a
working offer link, [join a full session](web/README.md#test-the-waitlist-locally) with
the services running. Cancel a booking to release capacity, then open **Review offer** in
the waitlisted guest's message. Opening the link does not accept the offer.

All four email types use the business name and venue time zone. The default accent is
`#0f766e`. To configure a business, set `tenant.email_colour` (six hexadecimal digits after
`#`) and `tenant.email_logo_url` (a public HTTPS image URL) on that business row in
`spotlock_booking`. Setting both to NULL restores the defaults. A logo is optional.

Cancellation mail reports the amount due, including zero. A positive refund generates a
separate receipt only after the payment provider reports success. Notifications read
session details and pending offers through the booking service at `SPOTLOCK_BOOKING_URL`
(default `http://localhost:8082`). Delivery timestamps prevent replays from resending
acknowledged messages. An expired or accepted offer is skipped.

Both the local stack and the hosted demo use Mailpit. Real email delivery would require a verified sender and an SMTP provider.

## Run the prediction data service

Start the local supporting services and load `POSTGRES_PASSWORD` as shown above.
Create the AI database once per local PostgreSQL volume.

```powershell
docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec postgres psql -U spotlock -d postgres -c 'CREATE DATABASE spotlock_ai;'
```

Build and run the service with Java 21. It consumes Kafka events, stores features
in PostgreSQL and serves staff predictions on port 8085. Restart the gateway after
updating the routes. Keycloak validates staff access. Training runs locally without
an external AI provider.

```powershell
.\mvnw.cmd -pl services/ai-service -am package -DskipTests
java -jar services/ai-service/target/ai-service-0.1.0-SNAPSHOT.jar
```

Make a booking through the local app. Open a SQL session with the command below.

```powershell
docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec postgres psql -U spotlock -d spotlock_ai
```

Replace the example UUID with the business ID from your local tenant. This query uses
the same restricted role as the worker. Run it again after check-in to see the count change.

```sql
BEGIN;
SET LOCAL ROLE spotlock_ai_runtime;
SET LOCAL spotlock.tenant_id = '00000000-0000-4000-8000-000000000001';
SELECT order_id, quantity, checkout_seconds, lead_seconds, converted, cancelled, failed, checked_in
FROM booking_features
WHERE tenant_id = current_setting('spotlock.tenant_id')::uuid
ORDER BY confirmed_at DESC LIMIT 10;
ROLLBACK;
```

The worker reads retained events on its first start. A missing hold or schedule leaves the
corresponding duration null. An empty check-in count alone cannot establish a no-show.
Run `.\mvnw.cmd -pl services/ai-service -am verify` with Docker for an isolated Kafka and PostgreSQL test.

### Reports, monthly usage and webhooks

Sign in as a manager or owner. Open **Bookings > Reports and usage** and
select the week with the previous and next controls. Download the CSV for
offering-level occupancy, net revenue, no-shows and waitlist refills. Monthly
usage uses UTC. Ticket counts begin with the issuance timestamp migration.

Owners can check key limits. PRO owners can subscribe approved HTTPS endpoints
and replay failed deliveries. See [plan and report definitions](docs/05-api-and-events.md#business-plan-and-reports)
and [webhook setup](docs/05-api-and-events.md#webhooks-to-tenants).

### Business API keys

Owners can issue a read-only key with `POST /api-keys` for session reports,
waitlist totals or recorded risk summaries. Save the token when it is issued. Send it from a server
in the `X-API-Key` header. Use `GET /api-keys` to find its ID and
`DELETE /api-keys/{id}` to revoke it.
See [business API keys](docs/05-api-and-events.md#business-api-keys) for scopes and retry behavior.

### Ask Claude about bookings

Start booking-service, ai-service and the gateway with PostgreSQL, Redis and
the usual local infrastructure. The reporting tools need a Spotlock business
key. The optional Anthropic drafting key is separate.

On Windows with Node 22+ and WinGet, run `node infra/setup-claude.mjs --install`
from the repository root to install Claude Desktop and add the Spotlock bridge.
For an existing installation, quit Claude Desktop and run
`node infra/setup-claude.mjs --config`. The helper finds the Windows profile
automatically and preserves other servers. If setup succeeds, skip step 2.
For multiple profiles or a custom location, follow step 2 manually.

1. Issue a business key with `sessions:read` for occupancy. Add `waitlist:read`
   and `risks:read` only if needed. Store the secret in the environment variable
   `SPOTLOCK_MCP_KEY` inherited by Claude Desktop. Keep it out of the repository.
2. Open Claude Desktop's developer settings and edit the configuration.
   Merge this entry into `mcpServers`, replacing the example path with the
   absolute path to this checkout. Use Node 22 or newer.

```json
{
  "mcpServers": {
    "spotlock": {
      "command": "node",
      "args": ["C:/Projects/Spotlock/infra/mcp-stdio.mjs"]
    }
  }
}
```

3. Fully quit and restart Claude Desktop with the environment variable set.
   Ask **What is our occupancy this week? Use Spotlock.** Approve the read
   and compare sold spots and capacity with the console for the same week.
   Approved results become available to the client. Use demo data for testing.

To check the bridge independently, run this in PowerShell with the key set.
The bridge connects only to the loopback gateway. Set `SPOTLOCK_MCP_PORT` if
the gateway uses a different port from 8080.

```powershell
@'
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"spotlock-check","version":"1"}}}
{"jsonrpc":"2.0","method":"notifications/initialized"}
{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"occupancy","arguments":{}}}
'@ | node infra/mcp-stdio.mjs
```

For a read-only local check with the same business key, run
`python infra/demo-mcp.py --local`. The [Phase 5 rehearsal](docs/07-cost-and-deployment.md#phase-5-local-rehearsal)
covers the model checks and the Claude Desktop recording.

See the [MCP tools](docs/05-api-and-events.md#read-only-mcp) and
[optional drafting assistant](docs/05-api-and-events.md#optional-drafting-assistant)
for permissions, data handling and provider setup.

### Review schedule and waitlist suggestions

Sign in as a manager or owner and open **Console > Bookings > Schedule and waitlist suggestions**.
Choose the week and session, then select **Review suggestions**. Previewing only records the
proposal for audit. It leaves the schedule, reservations and invitation order unchanged.

For a local example, sell all four spots of a session at least 24 hours in advance.
Leave room in the venue schedule immediately after it. Join the waitlist as a group
of three and then a group of two using different email addresses.

- **Apply extra session** publishes a separate session at the displayed time. Check
  staffing first. The existing guests and waitlist stay with the original session.
- **Apply waitlist order** changes the priority of the displayed groups the next time
  capacity opens. Offers still require enough spots for the entire group. Until approval,
  the existing order remains in effect. With no tenant estimates, the smaller group
  comes first in this example. If the order already matches, there is nothing to apply.

Review again for another action. Proposals expire after ten minutes. The booking service
can use the local AI service at `http://localhost:8085` via `SPOTLOCK_AI_URL`. Without
complete tenant estimates it shows a group-size suggestion with no attendance percentages.
See [approval rules](docs/05-api-and-events.md#manager-suggestions) for the exact criteria.

### Check a prediction in the console

Open **Console > Bookings** and choose **Show no-show risk** on an upcoming confirmed
booking. Allow time for the hold and order events to arrive. The percentage describes
the whole booking. The reasons show how the model responds when one value changes.
The console labels estimates based on synthetic data. **Useful** and **Dismiss** record
feedback only. They leave tickets, reminders, payments and capacity unchanged.

Copy the audit ID shown below the reasons. In the AI database, replace both example
UUIDs below with the tenant and audit IDs to inspect the saved result.

```sql
BEGIN;
SET LOCAL ROLE spotlock_ai_runtime;
SET LOCAL spotlock.tenant_id = '00000000-0000-4000-8000-000000000001';
SELECT id, order_id, model_version, training_source, input_hash, probability,
       reasons, created_at, decision, decided_at
FROM prediction_audit
WHERE tenant_id = current_setting('spotlock.tenant_id')::uuid
  AND id = '00000000-0000-4000-8000-000000000002';
ROLLBACK;
```

See [prediction eligibility and training](docs/05-api-and-events.md#ai-service)
for the history requirements and limitations of using ticket scans.

### Train and evaluate the synthetic no-show model

Build once with Maven Central access to cache the dependencies. Run the same
offline test as CI from the project root. The first command also runs the test.

```powershell
.\mvnw.cmd -U -pl services/ai-service -am package
.\mvnw.cmd -o -pl services/ai-service -am test "-Dtest=NoShowModelTest,SyntheticHistoryTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

The evaluation trains an in-memory Tribuo classifier from 4,000 synthetic bookings
and checks ROC AUC on 600 separate, fixed examples. It prints the score and fails
below 0.78. This is a regression check for the synthetic example only. See
[the evaluation design](docs/08-testing-strategy.md#synthetic-no-show-evaluation).

Export 100 additional synthetic bookings as CSV for a demo. This mode exits before
starting Spring, Kafka or the database connection. It leaves live bookings untouched.

```powershell
java -jar services/ai-service/target/ai-service-0.1.0-SNAPSHOT.jar --demo-history | Set-Content -Encoding ascii demo-history.csv
```

## What the booking core supports

- Owners with a business ID assigned in Keycloak can register the business and manage its venues, offerings, and schedules.
- Customers can browse published classes and timed-entry offerings, see how many spots remain, and reserve temporary holds. The concurrency test checks that exactly 50 of 1,000 requests can reserve a spot when capacity is 50.
- Saving a hold also saves a pending event in PostgreSQL. The outbox publisher delivers it to Kafka after the transaction commits.

Free and paid confirmations save an order event in the same transaction. Booking moves held spots to sold
only when the matching hold is active and unexpired. Every 500 ms the expiry job checks up to 100
due holds, releases their capacity and queues one hold.expired event per hold. Repeated delivery or a
second sweep cannot change the same hold twice. An order confirmation arriving after the deadline cannot
reclaim released capacity. The expiry event triggers compensation for an already captured payment.

## Pull request checks

Open a pull request targeting `main` and look at its **Checks** tab. GitHub runs
`./mvnw verify` on Java 21 with Docker available for Testcontainers and runs Trivy
against the repository for high and critical vulnerabilities and exposed secrets.
If the wrapper cannot start, CI uses the runner's Maven for both verification and the offline ranking tests.
Run both unit and integration tests locally with `.\mvnw.cmd verify` from the repository root with Docker Desktop running. Surefire runs unit tests and Failsafe runs the `*IT` integration tests.

SonarQube Cloud runs its automatic analysis separately and reports
**SonarCloud Code Analysis** on the pull request. Automatic analysis does not
show test coverage. When coverage reporting is needed, switch the SonarQube
project to CI-based analysis and configure the scanner in GitHub Actions.

## Documents

| # | Document | What it answers |
|---|---|---|
| 01 | [Product brief](docs/01-product-brief.md) | What, for whom, why, business model, scenario |
| 02 | [Requirements](docs/02-requirements.md) | Functional + non-functional requirements, user stories, acceptance criteria |
| 03 | [Architecture](docs/03-architecture.md) | arc42: services, flows, deployment, cross-cutting concepts |
| 04 | [Domain model](docs/04-domain-model.md) | Entities, rules, state machines, glossary |
| 05 | [API and events](docs/05-api-and-events.md) | REST endpoints, Kafka events, conventions |
| 06 | [Tech stack](docs/06-tech-stack.md) | Every tool, version, purpose, free-now vs paid-later |
| 07 | [Cost and deployment](docs/07-cost-and-deployment.md) | $0 plan, live demo setup, upgrade triggers |
| 08 | [Testing strategy](docs/08-testing-strategy.md) | TDD approach, test levels, load tests, AI evals |
| 09 | [Roadmap](docs/09-roadmap.md) | Phases, deliverables, definition of done |
| 10 | [UI specification](docs/10-ui-spec.md) | Screens, elements and behaviour |
| 11 | [New machine setup](docs/11-setup-new-machine.md) | What to install and which accounts to create |
| 12 | [Decision history](docs/12-decision-history.md) | Ideas considered, why Spotlock, owner's goals |
| 13 | [Execution plan](docs/13-execution-plan.md) | Dated daily schedule, cut lines, code-level decisions |
| 14 | [Setup runbook](docs/14-setup-runbook.md) | Exact setup steps taken, with problems and fixes |
| — | [ADRs](docs/adr/) | Architecture decision records |
| — | [CLAUDE.md](CLAUDE.md) | Context and rules for AI coding assistants |
