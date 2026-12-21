# 05 â€” API and events

Specification only. Endpoints are grouped by owning service; the gateway exposes them under one host.

## Conventions

| Topic | Rule |
|---|---|
| Base path | `/api/v1` (versioned in path) |
| Auth | `Authorization: Bearer <JWT>` (Keycloak). Public endpoints (availability, holds, checkout as guest) accept anonymous calls with rate limits; flash-sale holds also need `X-Admission-Token` |
| Tenant | Staff endpoints: tenant from JWT `tenant_id`. Public endpoints: tenant from the `{tenantSlug}` path segment |
| Idempotency | `Idempotency-Key` header required on every POST that creates or changes state; same key + same body â†’ same response |
| Errors | RFC 9457 Problem Details (`type`, `title`, `status`, `detail`, `instance`, plus `errors[]` for validation) |
| Pagination | `?page=&size=&sort=`; response `{ content[], page{ size, number, totalElements, totalPages } }` |
| Time | ISO 8601 with offset in responses; venue time zone included where relevant |
| Money | `{ "amount": "45.00", "currency": "EUR" }` (string decimal) |
| Concurrency | `ETag` / `If-Match` on staff updates of offerings and slots |

## booking-service

### Business plan and reports

Owners can read `GET /tenant/plan` for the current plan, active key count,
key limit and webhook eligibility. Provision plans through the existing tenant
record. FREE and PRO allow 3 and 25 active API keys respectively by default
(`spotlock.plan.free-keys` and `spotlock.plan.pro-keys`). Key creation locks
the tenant before counting. A full plan returns 409 on new issuance and still
permits retries and revocation. A downgrade preserves previously issued keys.

Managers and owners can open **Bookings > Reports and usage**. The weekly CSV
combines the selected business-local period from `/slots` with these GET routes.

| Path | Result |
|---|---|
| `/reports/sales?from&to&zone` | Issued orders by session and currency. Net amounts are decimal strings after the recorded cancellation refund. Ended sessions contribute valid and used tickets to the no-show denominator. |
| `/reports/refills?from&to` | Offered spots per session and spots still held by converted waitlist bookings |
| `/usage/orders` | UTC months with issued bookings and tickets. Ticket position one records the booking. Later cancellations do not erase usage. Older tickets without issuance times are excluded. |
| `/usage/ai` | UTC months with audited no-show scores and successful assistant drafts. A saved draft replay does not add usage. |

Periods start at `from` inclusive and end at `to` exclusive, up to 31 days.
The console groups sessions by offering, separates currencies and divides total
counts before rounding. A missing denominator appears as N/A. The refill rate
measures converted spots over all offered spots, including expired invitations.
The API uses tenant-scoped SQL views over individual issuance and audit records.
It does not publish billing events to Kafka.

### Business API keys

The gateway currently serves these paths without a version prefix. Only an owner
signed in with a Keycloak bearer token can manage keys for their business.

| Method | Path | Result |
|---|---|---|
| POST | `/api-keys` | Send a fresh UUID in `Idempotency-Key` and a JSON body such as `{"scopes":["sessions:read","waitlist:read"]}`. Returns 201 with `id` and a one-time `token`. |
| GET | `/api-keys` | Lists IDs, scopes, creation times and revocation times. Secrets and hashes are excluded. |
| DELETE | `/api-keys/{id}` | Revokes the key. Repeated deletes return 204 and preserve the original revocation time. Another business's key returns 404. |

Choose one or more scopes. Empty or unknown scopes return 400. Repeating the same
creation request returns 200 with the same ID and no usable token. Reusing the
request ID with different scopes returns 409. If the original response was lost,
revoke the key and create a replacement with a new request ID.

Send the token in `X-API-Key` from a server over HTTPS. Keep it out of browser
code, URLs and logs. The service stores a SHA-256 digest of a random 32-byte
credential and looks up the active key on each request. The matching record
supplies the tenant for the read. No tenant input is needed.

| Scope | GET path | Data |
|---|---|---|
| `sessions:read` | `/api/slots` | Same report and date filters as the staff session list |
| `risks:read` plus `sessions:read` | MCP tool `no_show_risks` | Recorded risk averages by session and training source |
| `waitlist:read` | `/api/slots/{id}/waitlist` | Waiting groups and requested spots as `groups` and `spots`, excluding offered or expired entries |

A missing, invalid or revoked key returns 401. A valid key missing the required
scope returns 403. A waitlist outside the key's tenant returns 404. API keys
do not grant staff roles or authorize writes.

### Booking routes

| Method | Path | Who | Purpose | Req IDs |
|---|---|---|---|---|
| POST | `/tenants` | signed-in user | Create tenant (becomes OWNER) | TEN-1 |
| GET/PATCH | `/tenant` | OWNER | View/update own tenant settings | TEN-1 |
| CRUD | `/venues`, `/resources` | MANAGER+ | Manage venues and resources | OFF-1 |
| CRUD | `/offerings` | MANAGER+ | Manage offerings, price tiers, policy | OFF-2..6 |
| PUT | `/offerings/{id}/schedule` | MANAGER+ | Set recurrence + exceptions; regenerates future slots | OFF-4, OFF-5 |
| GET | `/slots?offeringId&from&to` | STAFF+ | Sessions with sold, held and capacity. Optional local dates from (inclusive) and to (exclusive), up to 31 days. Defaults to this Monday through Sunday in the tenant timezone. | RPT-1, RPT-2 |
| PATCH | `/slots/{id}` | MANAGER+ | Change capacity / close / cancel | OFF-5 |
| GET | `/public/{tenantSlug}/offerings` | public | Published offerings | AVL-1 |
| GET | `/public/{tenantSlug}/offerings/{id}/availability?from&to` | public | Slots with remaining capacity or seat states | AVL-1 |
| POST | `/public/{tenantSlug}/holds` | public | Create hold `{ slotId, quantity | seatIds[] }` â†’ `201` with `expiresAt`; `409` if not enough capacity | AVL-2,3 |
| DELETE | `/public/holds/{holdId}` | holder | Release hold | AVL-4 |
| POST | `/public/{tenantSlug}/waitlist` | public | Join waitlist `{ slotId, quantity, email }` | WL-2 |
| GET | `/public/waitlist-offers/{offerId}?tenantSlug=demo-studio` | offer holder | Preview the group size, session and deadline | WL-3 |
| POST | `/public/waitlist-offers/{offerId}/accept?tenantSlug=demo-studio` | offer holder | Accept â†’ creates hold | WL-3 |
| GET | `/suggestions?slotId={uuid}` | MANAGER+ | Preview demand and waitlist suggestions | AI-2, AI-3, WL-4 |
| POST | `/suggestions/{id}/apply` | MANAGER+ | Apply one reviewed proposal using a UUID in `Idempotency-Key` | AI-6 |
| POST | `/waitlist/{slotId}/offers` | MANAGER+ | Send offers to selected entries | WL-3 |

#### Manager suggestions

The booking service owns both routes. The authenticated manager or owner reviews a
single upcoming published session. The response contains the total spots requested by
waiting groups and separate optional session and ranking proposals. Each proposal has its
own ID. The preview records the input hash, rule or model version, actor and output in
`suggestion_audit`. Invitations, customer contact details and access tokens are excluded.

A schedule proposal requires a fully sold session at least 24 hours ahead and demand
for at least half its capacity, rounded up, with a minimum of two spots. Holds do not
count as sales. The proposed session follows the original immediately, using the
offering duration and original capacity. It must fit the same venue day, avoid other
slots, blackouts and schedule exceptions, and have an unambiguous start time. Approval
creates an open slot and a `slot.created` outbox event. A recurring schedule also gets
an ADD exception so its next refresh retains the new session.

The current queue is first-come unless a manager has approved a different order.
The booking service requests estimates from the AI service via
`GET /internal/waitlist-estimates?slotId={uuid}` using the manager's bearer token.
Ranking requires at least two waiting groups. The AI service uses tenant history,
party size, time to the session and a common
four-minute checkout assumption. These are group estimates. No personal attendance
history or synthetic model is used to prioritize individuals. If every waiting group
has an estimate, sort by estimated attendance descending, then by smaller group size.
With missing estimates, use smaller groups first for the entire queue. Equal groups
keep their current order. New entries follow the approved groups.

Only the reviewer may apply a proposal. The server reloads the stored proposal and
rechecks the session, queue and venue availability under locks. A successful apply
or same-key retry returns 204. An expired preview (ten minutes), changed queue or
conflicting key returns 409. Missing or inaccessible proposals return 404.
Applying priority never sends an offer directly.

#### Automatic waitlist offers

Join a full, open session with a positive quantity up to the smaller of slot capacity and the
offering's per-order limit. Include an `Idempotency-Key` of 1 to 128 characters. The API returns
202 for a new entry or a duplicate active email on this slot. Email matching ignores case.
A key reused with different details returns 409. A session with available spots also returns 409.

A cancellation, hold release or expiry makes offers in the same transaction that frees capacity.
The first waiting group that fits receives its whole quantity. Larger groups keep their position.
Each offer counts against `slot.held` immediately and lasts up to two hours, capped by booking close
and session start. The expiry job releases unanswered offers and repeats selection under the slot lock.

Use the entry ID as the offer ID. The offer preview and acceptance require the business slug and
the private `X-Offer-Token` header. A wrong token returns 404. An expired offer returns 410.
Acceptance requires an `Idempotency-Key` and converts the reserved quantity to a normal checkout
hold of up to eight minutes. Repeated acceptance returns the original hold without extending it.
The order service still enforces per-customer purchase limits.

The `booking.waitlist` topic uses the slot ID as the key. Its offer-created event contains a private
invitation token and contact address for delivery. Restrict access to that topic and the outbox.
Do not log invitation URLs or tokens.

#### Try the booking API through the local gateway

With the booking service and gateway running, you can read the OpenAPI description
and list published offerings for an existing business.

```powershell
curl.exe -fsS http://localhost:8080/booking/v3/api-docs
curl.exe -i http://localhost:8080/public/demo-studio/offerings
curl.exe -i http://localhost:8080/venues
```

Replace `demo-studio` with your business slug. A valid public request returns
`200` and a JSON array. An unknown slug returns `404`. The venues request above
returns `401` until you attach an authorized Keycloak token. Look for
`X-Correlation-Id` in the response headers.

#### Hold spots temporarily

Send `POST /public/{tenantSlug}/holds` with an `Idempotency-Key` header and JSON
such as `{"slotId":"<slot ID from availability>","quantity":2}`. The endpoint
returns `201` with `holdId`, `slotId`, `quantity`, and `expiresAt`. A hold expires
after eight minutes or at the slot start, whichever comes first. Use the same
key only when retrying the same request. Reusing the key with different input
or trying to hold unavailable capacity returns `409`.


#### Import a seated event

Use an owner token and a venue belonging to the same business. The
[Colombo Jazz Night example](../services/booking-service/src/test/resources/seated-event.json)
has six seats across the floor and balcony. From the repository root in
PowerShell, set `$token` and `$venueId` for your local business and run

```powershell
$api = 'http://localhost:8080'
$headers = @{ Authorization = "Bearer $token" }
$event = Get-Content -Raw services/booking-service/src/test/resources/seated-event.json | ConvertFrom-Json
$event.venueId = $venueId
$created = Invoke-RestMethod -Method Post -Uri "$api/offerings" -Headers $headers -ContentType 'application/json' -Body ($event | ConvertTo-Json -Depth 8)
$saved = Invoke-RestMethod -Uri "$api/offerings/$($created.id)" -Headers $headers
$saved.seatMap | Format-Table id, section, row, number, zone, accessible
```

For `SEATED_EVENT`, send one seat per place in `capacity`. Give each seat
a unique ID and a unique combination of section, row and positive seat
number. Each zone must exactly match a unique price tier name.
`accessible` defaults to false. Use the same request format with
`PUT /offerings/{id}` to replace the map. Other offering types omit
`seatMap`. To publish, set `status` to `PUBLISHED` and submit the full offering.
Publishing fixes the venue, seat layout and prices. Waitlists are disabled for
seated events.

#### Hold one assigned seat

Use a scheduled slot from a published seated event. For example, to reserve
the accessible floor seat in the example above, send this body to
`POST /public/{tenantSlug}/holds` with a fresh `Idempotency-Key` header,
substituting the actual slot UUID.

```json
{"slotId":"00000000-0000-0000-0000-000000000001","seatIds":["F-A1"]}
```

Supply exactly one seat ID and omit `quantity`. A successful response includes
the selected ID in `seatIds`, a quantity of one and the hold expiry. Checkout
accepts only that seat's price zone. Retrying the same request with the same
key returns the original hold. A competing claim or changing the seat on a
retry returns `409`. Unknown seats return `404`. If Redis is unavailable, new
seat claims return `503`.

Redis uses an expiring key per tenant, slot and seat. PostgreSQL keeps one
active or converted hold per seat even if Redis loses the key. Confirmation
checks the hold version and expiry before moving capacity from held to sold.
Release, expiry processing and sale cancellation free the seat for reuse.

#### Watch a seated session

Open `GET /public/{tenantSlug}/slots/{slotId}/seat-events` through the gateway
with EventSource. On each connection, load `GET /public/{tenantSlug}/slots/{slotId}/seats`.
The snapshot includes the slot version and seats in layout order with their
section, row, number, zone, accessibility flag and state. The gateway streams
`seat` events such as `{"seatId":"A1","version":7,"state":"HELD"}`.
States are `AVAILABLE`, `HELD` and `SOLD`. Ignore older or duplicate versions.
Fetch another snapshot after a gap or reconnect. The browser also checks the
snapshot every 30 seconds to recover from missed events.

#### Read public availability

List published offerings with `GET /public/{tenantSlug}/offerings`.
For one offering, call `GET /public/{tenantSlug}/offerings/{id}/availability`
with `from` and `to` as ISO 8601 timestamps with an offset. For example,
`from=2026-12-02T00:00:00Z&to=2026-12-09T00:00:00Z`. The start is inclusive
and the end is exclusive.

The response contains `offeringId`, the venue's `timeZone`, and future open
`slots`. Each slot contains `slotId`, `startsAt`, `endsAt`, and
`remainingCapacity` (capacity minus held and sold spots). An offering with
no matching slots returns an empty list. An offering that is unpublished,
unknown, or under a different business slug returns `404`. Neither endpoint
requires sign-in.


#### Replace a weekly schedule

Send this JSON to `PUT /offerings/{id}/schedule` with an owner or manager token.

```json
{
  "recurrence": {
    "validFrom": "2026-12-01",
    "validThrough": "2027-06-30",
    "intervalWeeks": 1,
    "startTimes": { "MONDAY": ["09:00", "11:00"], "WEDNESDAY": ["18:00"] }
  },
  "blackoutDates": ["2026-12-21"],
  "slotExceptions": {
    "2026-12-14T09:00:00": { "action": "CAPACITY", "capacity": 4 },
    "2026-12-16T18:00:00": { "action": "CANCEL" },
    "2026-12-19T10:00:00": { "action": "ADD", "capacity": 6 }
  }
}
```

The dates and times use the venue's time zone. The validity dates are inclusive.
The exception fields are optional. A blackout skips recurring slots for the date.
An explicit `ADD` can open a one-off slot on a blackout date. `CANCEL` and
`CAPACITY` apply to a generated slot at the given time.

A successful replacement returns `204`. It updates unoccupied future slots in the
120-day window and preserves past or occupied slots. The refresh job extends the
window after the venue's local midnight.

## order-service

Checkout returns `201 Created` with a price snapshot. The holder submits customer name, email, optional phone, and tier selections as `{name, quantity}`. The order service uses booking's prices and requires one currency. A paid order stays `PENDING_PAYMENT` and includes a Stripe test-mode `clientSecret`. A zero-total order is immediately `CONFIRMED` with no PaymentIntent. A signed Stripe test-mode payment_intent.succeeded event confirms the pending order only while its hold is active. Booking consumes the confirmation asynchronously to convert held capacity to sold.

### Booking limits (AVL-5)

Booking checks the offering's `maxPerOrder` when reserving a hold and returns that limit through
`GET /internal/holds/{id}`. Deploy booking before order when updating existing services.
Order checks the current limit again at checkout. For guest checkout the same ceiling applies to
the total quantity for one tenant, slot and trimmed, case-insensitive customer email. This is
a limit per email address. It cannot identify a person using multiple addresses.

Confirmed orders and unexpired pending orders count. Anonymous holds still reserve capacity but
have no email until checkout. Failed, cancelled, expired and refunded orders do not count.
Concurrent checkouts for the same email and slot serialize in PostgreSQL. A retry of the same
hold resumes its order. A new order above the limit returns `409` before payment initiation,
without saving an order or publishing an event. The hold remains subject to its original expiry.

While the hold is active, repeating the same checkout resumes the saved order and uses its original prices and Stripe idempotency key. Missing or expired holds return `404`, checkout with different customer details or tiers for the same hold returns `409`, and unavailable hold validation or payment initiation returns `503`.

| Method | Path | Who | Purpose | Req IDs |
|---|---|---|---|---|
| POST | `/public/orders` | holder | Create order from hold `{ holdId, customer, tiers[] }` â†’ payment client secret | BKG-1, PAY-1 |
| GET | `/public/orders/{id}` | guest with `X-Order-Token` returned by POST (24 hours) | Order status, total and issued QR tickets | TKT-2 |
| GET | `/public/orders/{id}/cancel` | guest with `X-Order-Token` | Preview the refund or read a previous cancellation | WL-1, PAY-5 |
| POST | `/public/orders/{id}/cancel` | guest with `X-Order-Token` | Confirm with `Idempotency-Key` and `{ "expectedRefund": 4500.00 }` | WL-1, PAY-5 |
| POST | `/webhooks/stripe` | Stripe (signature verified) | Payment events | PAY-1, PAY-6 |
| GET | `/orders` | STAFF+ | List one week by local `from` date, IANA `zone` and optional `status` | RPT-3 |
| POST | `/orders/{id}/resend` | STAFF+ | Queue a confirmation to the original recipient after a previous delivery | NOT-1 |
| GET | `/orders/{id}/cancel?choice=POLICY` | MANAGER+ | Review policy or full refund | WL-1, PAY-5 |
| POST | `/orders/{id}/cancel?choice=POLICY` | MANAGER+ | Confirm the selected refund | WL-1, PAY-5, PRV-3 |
| POST | `/orders/{id}/remind` | STAFF+ | Queue one confirm-or-release email per upcoming booking | WL-5 |
| POST | `/public/orders/{id}/attendance` | guest with `X-Order-Token` | Confirm attendance after a reminder | WL-5 |
| POST | `/orders/walk-in` | STAFF+ | Walk-in booking paid offline | RPT-5 |
| POST | `/check-ins` | STAFF | Validate a scanned QR `{ slotId, payload, door, deviceId }` â†’ result | TKT-3 |
| GET | `/check-ins/manifest?slotId` | STAFF | Ticket list for offline scanning | TKT-4 |
| GET | `/tickets/{id}.ics` | holder | Calendar file | API-3 |

### Walk-ins and reminders

In Console > Bookings, staff can reserve an upcoming published session using the business
slug from the authenticated slot report. Collect cash or take a card payment at the venue
while the hold is active. Submit the following request with a UUID in `Idempotency-Key`.

```json
{
  "booking": {
    "holdId": "00000000-0000-4000-8000-000000000001",
    "customer": {"name": "Sam", "email": "sam@example.org"},
    "tiers": [{"name": "Adult", "quantity": 2}]
  },
  "method": "CARD_PRESENT",
  "expectedTotal": 25.00,
  "currency": "USD"
}
```

The method is `CASH` or `CARD_PRESENT`. The service verifies the tenant, current price and
customer limit before recording the sale and staff identity. A new sale returns 201.
Repeat the same request and key after a lost response to recover a confirmed sale (200).
Tickets follow normal hold conversion. For cancelled or expired walk-ins, staff must reconcile
the manual refund amount in Bookings with the venue's payment records before returning money.

Send a reminder after confirmation delivery and before the session starts. Both reminder
and attendance POSTs require a UUID in `Idempotency-Key`. The `order.reminder` event queues
a signed ticket link valid for 24 hours. Opening the link shows the refund preview without
changing inventory. Confirming attendance keeps the tickets. Releasing all spots uses the
existing cancellation endpoint and its expected refund check. An unanswered reminder keeps
the original booking.

### Door check-in

Both endpoints require a `spotlock-web` bearer token for an owner, manager or staff member.
The service gets the business and operator from the verified token. Responses use `no-store`.
Download `GET /check-ins/manifest?slotId={uuid}` for one session. Each row gives the ticket and
order IDs, guest name, position, first use time and door, and a SHA-256 fingerprint of the signed
QR string. The manifest omits raw ticket codes, signing keys and email addresses.

Send `POST /check-ins` with a fresh UUID in `Idempotency-Key` per scan. Supply `slotId`, `door`,
a device UUID in `deviceId`, and exactly one of the signed QR `payload` or a staff-selected
`ticketId`. The latter supports manual lookup and offline sync. Optional `scannedAt` records
the device time in UTC, capped at the server time.

| Result | Meaning |
|---|---|
| `VALID` | First admission or a retry of the same successful scan |
| `ALREADY_USED` | A different scan won. Display its door and use time |
| `WRONG_EVENT` | A verified ticket belongs to another session |
| `INVALID` | Unrecognized, tampered, cancelled or outside the staff member's business |

The order service locks the ticket and writes one `ticket.checked-in` outbox event on first use.
A retry reuses the same scan ID, device, operator and door. When two disconnected devices scan
the same ticket, the first successful server transaction wins. The second device flags the
conflict for review. Device time cannot displace a committed check-in.

### Customer cancellation

The ticket link carries the signed guest token in its fragment. The browser removes the fragment
and sends the token in the request header. Opening the link never cancels an order. The same
24-hour expiry applies to receipt and cancellation access. Invalid links return 404.

The preview returns `refund` in major units, `currency`, `cancelled`, `refunded` and the policy for
an eligible booking. Cancellation applies to every ticket in the order. Before the session starts,
all tickets must be issued and valid. The order service recalculates at confirmation under an
order lock. A changed amount or ineligible booking returns 409. The guest must review again.

The offering's cancellation policy is snapshotted as JSON text during checkout. Blank or absent
policies use the [example policy](04-domain-model.md#cancellation-policy-model). Unreadable
policies and orders missing the session start cannot be cancelled online. Compare elapsed time
using the stored start instant. At exactly 48 hours the default refund is 100%, at exactly
24 hours it is 50%, and later it is zero. Round once on the paid order total using HALF_UP.

On success the order stays `CANCELLED` and its tickets are invalid. The order ID enforces a
single cancellation even if a retry uses another key. A positive amount queues one refund.
Poll the preview until `refunded` is true for that amount. Zero never calls Stripe.
Booking consumes `order.cancelled` and releases the converted hold's sold spots once.

### Staff cancellation

Owners and managers use their console bearer token. Use the same choice on preview and
confirmation. `POLICY` uses the saved rules before the start and gives zero once the session
starts. `FULL` returns the entire payment. Both require a confirmed order with all tickets valid.
Send an `Idempotency-Key` and the preview amount as `expectedRefund` in the JSON body.
A changed amount returns 409. A repeat cancellation returns the original result.

The same transaction invalidates tickets, records the cancellation, queues any positive refund
and writes the outbox event. Migration V10 adds `staff_cancellation_audit` with the tenant,
order, JWT subject, choice, amount, currency and time. The record describes the staff decision.
Check `refunded` on the preview for payment completion.

## notification-service

### Internal mail delivery

Booking, order and notification services share `SPOTLOCK_NOTIFICATION_SECRET` (at least
32 characters). The notification service supplies it in `X-Notification-Key`. The following
routes are internal and are excluded from the public gateway.

| Service | Method and route | Purpose |
|---|---|---|
| Booking | GET `/internal/notifications/{tenant}/sessions/{slot}` | Business name, colour, logo, activity, start and venue zone |
| Booking | GET or POST `/internal/notifications/{tenant}/offers/{id}` | Read a pending offer or acknowledge delivery |
| Order | GET or POST `/internal/confirmations/{tenant}/{order}` | Read pending confirmation details or acknowledge delivery |
| Order | GET or POST `/internal/confirmations/{tenant}/{order}/{kind}` | Read or acknowledge `CANCELLATION` or `REFUND` separately |

A pending lookup returns 204 if there is nothing to send. Each consumer checks the stored
recipient and eligibility before delivery. For offers the browser link ends in
`/{tenantSlug}/{offeringId}#offer={offerId}&token={token}`. The expiry and session start
are displayed in the venue time zone. Acknowledgements follow SMTP acceptance. Kafka retries
failed sends. A crash between SMTP acceptance and acknowledgement can duplicate a message.

### Planned management APIs

| Method | Path | Who | Purpose |
|---|---|---|---|
| GET | `/notifications` | STAFF+ | In-app notifications |
| CRUD | `/templates` | OWNER | Branding/language overrides |

## ai-service

The service stores booking features and serves staff estimates via the gateway.
The default internal URL is `http://localhost:8085` (override with `SPOTLOCK_AI_URL`).
The service uses `AI_PORT` and the same `SPOTLOCK_ISSUER_URI` as the order service.
The Kafka group `ai-booking-features-v1` reads version 1 events from `booking.holds`,
`orders`, `booking.waitlist` and `tickets`. The worker records one fact per tenant,
event type and subject in `feature_event`. It also deduplicates by tenant and event ID.
It ignores reminder emails, waitlist offer tokens and unlinked legacy scans.

The tenant-scoped `booking_features` view joins each confirmation with its original hold,
conversion, cancellation, failure and successful ticket scans. The join works regardless
of delivery order. Checkout time runs from hold creation to confirmation. Lead time runs
from confirmation to session start. Quantity and both durations are model inputs.
Conversion, cancellation, failure and attendance are outcomes and must stay out of the inputs.
No raw event bodies, contact information, door names or QR codes are stored.

| Method | Path | Who | Purpose |
|---|---|---|---|
| GET | `/predictions/no-show?slotId={uuid}` | STAFF+ | Score eligible orders, optionally filtered by `orderId` |
| POST | `/predictions/{id}/decision?decision=USEFUL` | Original staff requester | Save feedback with a UUID in `Idempotency-Key` |

The service derives staff identity and tenant from the verified web JWT. The GET returns
a non-cacheable array of `orderId`, `probability` (0 to 1), `reasons`, `auditId`,
`trainingSource` and `modelVersion`. Only upcoming converted bookings with complete
durations, no check-ins, no failure and no cancellation qualify. No matches return 404.
Each score and its reasons are saved in the same transaction before the response leaves
the service. The SHA-256 input hash covers quantity, checkout seconds and lead seconds
in that order, separated by vertical bars. Feedback is optional. Repeating the same
`USEFUL` or `DISMISSED` choice with the same key returns 204. Changing it returns 409.

Each tenant model uses up to 4,000 recent eligible bookings from sessions that ended
at least 48 hours ago and had at least one ticket scan. A booking with no scans in
such a session is treated as a possible no-show. Incomplete scanning can bias estimates.
At least 100 rows including 10 examples of each outcome are required for `TENANT`.
Otherwise the service uses the labeled `SYNTHETIC` demo model. Models are cached by
tenant for 15 minutes. Explanations compare the actual score with one input at a time
set to a reference value (two spots, four minutes in checkout or 14 days of lead time).
The two largest material differences describe model behavior, not causes of attendance.

### Read-only MCP

Send JSON-RPC 2.0 to `POST /mcp` with a business `X-API-Key`. The stateless
Streamable HTTP transport returns JSON replies, accepts notifications with 202
and has no SSE stream. Browser origins are rejected. The AI service asks booking
to validate each key through an internal route. Discovery and execution use the
same scope checks. Arguments never include a business ID.

| Tool | Required scopes | Result |
|---|---|---|
| `occupancy(from,to)` | `sessions:read` | Sold spots divided by total capacity, excluding cancelled sessions and ignoring holds. The percentage is null when capacity is zero. |
| `list_sessions(date)` | `sessions:read` | The day's sessions in the business time zone |
| `session_details(slotId)` | `sessions:read` | Timing, status, capacity and counts |
| `waitlist(slotId)` | `waitlist:read` | Waiting groups and requested spots |
| `no_show_risks(date)` | `sessions:read` and `risks:read` | Latest recorded probabilities averaged by session and training source for active, unscanned bookings. Unassessed bookings are omitted. |
| `sales_summary(from,to)` | `sessions:read` | Current sold spot counts by session and in total, excluding cancelled sessions. No financial amounts. |

Dates use YYYY-MM-DD. Omit both range arguments for this Monday through Sunday
or pass an inclusive start and exclusive end up to 31 days apart. Session IDs
are UUIDs. See [local client setup](../README.md#ask-claude-about-bookings).

### Optional drafting assistant

Owners and managers send `POST /assistant/messages` with a Keycloak bearer token,
a UUID `Idempotency-Key` and `{"prompt":"Draft a reminder for tomorrow at 9."}`.
A successful response contains `draft`. No message is sent to a customer. Staff
receive 403. An unconfigured or different tenant receives 404.

Configure one business per AI service deployment using `SPOTLOCK_ASSISTANT_TENANT`
(the business UUID), `SPOTLOCK_ASSISTANT_MODEL` (an available Anthropic model ID)
and `SPOTLOCK_ASSISTANT_KEY` (the owner's provider key). Keep the key in the
service environment. Only enable this when the owner accepts provider charges.
The provider receives the prompt (up to 2,000 characters) plus a fixed drafting
instruction. Avoid customer data. The audit stores the draft, model, actor,
input digest and request ID. A successful retry by the same actor returns the
saved draft. Changing the actor or prompt for the same ID returns 409.
Owner settings via `PUT /settings/ai` remain planned.

## waiting-room-service

The gateway routes sale configuration and queue requests to port 8086
(`SPOTLOCK_WAITING_ROOM_URL`). The service uses the existing Redis and
Keycloak settings. The implemented endpoints are listed below.

| Method | Path | Who | Purpose |
|---|---|---|---|
| POST | `/sales` | MANAGER+ | Create a sale for an offering owned by the caller's tenant |
| GET, PUT, DELETE | `/sales/{saleId}` | MANAGER+ | Read a sale, replace its limits before the first join, or remove the sale and queue |
| GET | `/sales/{saleId}/stats` | STAFF+ | Read waiting, admitted, sold and blocked counts for the caller's tenant |
| POST | `/public/sales/{saleId}/queue` | public | Join queue â†’ visitor id + position |
| GET | `/public/sales/{saleId}/queue/{visitorId}` | visitor | Read current position |

Both POSTs require an `Idempotency-Key` of 1–128 characters. Use a fresh,
unguessable UUID per visitor and keep the visitor ID private. Joining requires
no body. Both queue endpoints return `visitorId`, one-based `position` and
`provisional`. The Redis server clock determines when the sale opens. Before
opening, each visitor draws one random score and later draws can change their
rank. From opening onward new visitors follow the entire draw in arrival order.

Sale creation accepts `offeringId`, UTC `opensAt`, `admissionRatePerMinute`
and `maxPerPerson`. PUT takes just the two positive limits. Redis retains the
sale and queue until 24 hours after opening. The booking service binds the sale
to the offering for that period. Only one sale can be active per offering.

The scheduler admits the next visitors in rank order up to the configured
rate in a rolling 60-second window across replicas. Queue responses include
`estimatedWaitSeconds`. An admitted visitor has position zero and receives
`admissionToken` and `expiresAt`. Polling again does not extend the five-minute
deadline. After expiry, join again with a new key. Keep the pass out of URLs
and logs.

When availability includes a non-null `saleId`, send the usual hold body to
`POST /public/{tenantSlug}/sales/{saleId}/holds` with `X-Admission-Token` and
`Idempotency-Key`. The gateway verifies the signed pass locally. Booking also
checks the slot's business, offering, active sale and quantity limit, including
requests on the original hold URL. A missing or invalid pass returns `403`.
One pass can create one hold. Retrying the same request with its original key
returns that hold. The limit applies per queue visitor, not across devices.

The gateway limits queue and hold traffic by IP and also by account for signed-in
callers. Each route has its own bucket with a default refill of 20 requests per
second and a burst capacity of 40. Enable `SPOTLOCK_TRUST_PROXY` only behind
one trusted proxy that sets the client address and prevents direct gateway access.

Sale stats combine a Redis snapshot with a separate booking database query.
`waiting` counts queued visitors and `admitted` counts admissions, including
expired passes. `sold` sums ticket quantities on converted holds linked to the
sale since migration V18. Cancelled holds drop out. `blocked` counts HTTP 429
responses on paths containing that sale ID. Repeated retries can count multiple
times. See the [local load tests](../load-tests/README.md) for usage.

## Kafka topics and events

Envelope for every event: `eventId` (UUID), `type`, `version`, `occurredAt` (UTC), `tenantId`, `correlationId`,
`payload`. Published via outbox; consumers idempotent on `eventId`.

| Topic | Key | Event types | Producer | Consumers |
|---|---|---|---|---|
| `booking.holds` | slotId | `hold.created`, `hold.expired`, `hold.released`, `hold.converted` | booking | order, ai, gateway (seat SSE) |
| `booking.slots` | slotId | `slot.created`, `slot.capacity-changed`, `slot.cancelled`, `seat.state-changed` | booking | order, notification, ai, gateway |
| `booking.waitlist` | slotId | `waitlist.joined`, `waitlist.offer-created`, `waitlist.offer-expired`, `waitlist.offer-accepted` | booking | notification, ai |
| `orders` | orderId | `order.created`, `order.confirmed`, `order.failed`, `order.cancelled`, `order.refunded` | order | booking, notification, ai |
| `tickets` | slotId | `ticket.issued`, `ticket.checked-in` | order | ai, notification |
| `waiting-room` | saleId | `visitor.admitted`, `visitor.blocked` | waiting-room | ai, gateway |
| `usage` (planned) | tenantId | `usage.recorded` (bookings, tickets, AI calls) | all | future billing |
| `*.retry`, `*.dlt` | same | failed deliveries | consumers | ops replay UI |

For `hold.created`, the booking service saves the hold and its event in one
PostgreSQL transaction. The relay sends the pending event to `booking.holds` and
marks it published after Kafka acknowledges it. A retry of the hold request
reuses the original event. If the relay crashes after Kafka acknowledges a
message and before PostgreSQL records it, the message can be sent again with
the same `eventId`. Consumers use that ID to identify duplicates.

Free checkout and successful payment each write one `order.confirmed` event to the order outbox
when the order first becomes confirmed. The relay marks a message published only after Kafka acknowledges it.
Booking checks the tenant, hold, slot and quantity. It records the event ID in the same transaction
so a failed attempt can be retried and duplicate deliveries are ignored. A conditional update changes an active, unexpired
hold to `CONVERTED` and moves its quantity from held to sold in the same transaction.
At or after the deadline, the expiry job can change an active hold to `EXPIRED`, reduce held capacity
and write `hold.expired` atomically. The hold status prevents a replay from moving capacity twice.

A signed `payment_intent.payment_failed` event for a pending order queues `order.failed`.
Booking releases an active hold once and emits `hold.released`. A successful conversion emits
`hold.converted`. Only this acknowledgement permits ticket issuance. Order-service verifies the
tenant, order, hold, slot and quantity and creates one ticket per position. The signed payload is
`v1.tenantId.orderId.slotId.ticketId.signature`, with a Base64URL HMAC-SHA256 over all preceding fields.
Signature verification alone does not establish whether a ticket is still valid or has been used.

If a captured payment arrives late or booking reports expiry before conversion, the order service
stores a refund request keyed by order and intent. The refund worker uses the same idempotency key
on retries and checks pending refunds by ID. A successful refund publishes `order.refunded` in
the transaction that records completion. Late payments become `REFUNDED`. Cancelled orders
keep the `CANCELLED` status. Pending or failed refund attempts do not publish a receipt event.

### Payment and ticket event flow

Order publishes `order.confirmed` on `orders` keyed by order ID. Booking replies with
`hold.converted` on `booking.holds` keyed by slot ID. Both messages carry the same order,
hold, slot and quantity, with separate event IDs. Neither message contains the guest email.
Replaying a payment must leave one confirmation, one capacity change and one ticket per position.

### Key payloads (fields)

| Event | Payload fields |
|---|---|
| `hold.created` | holdId, slotId, quantity, seatIds[], expiresAt |
| `hold.expired` | holdId, slotId, quantity, expiresAt |
| `order.confirmed`, `order.failed`, `hold.converted`, `hold.released` (v1) | orderId, holdId, slotId, quantity, optional startsAt and endsAt |
| `order.cancelled`, `order.refunded` (v1) | orderId, holdId, slotId, quantity, optional startsAt and endsAt |
| `waitlist.offer-created` | offerId, entryId, slotId, offeringId, tenantSlug, quantity, email, expiresAt, token |
| `ticket.checked-in` | ticketId, orderId (absent on older events), slotId, scannedAt, door, result |
| `seat.state-changed` | slug, slotId, seatId, version, state |

## Webhooks to tenants

The booking service handles subscriptions and delivery for the current demo.
Only PRO owners can subscribe or replay. Configure `SPOTLOCK_WEBHOOK_URLS`
with comma-separated, exact HTTPS URLs of trusted receivers (no query, credentials
or fragment) and `SPOTLOCK_WEBHOOK_SECRET` with a dedicated random deployment
secret of at least 32 characters. Without both settings, delivery is disabled.
No redirects are followed. Keep the secret stable. Rotating it requires replacing
subscriptions and updating receiver keys.

| Method | Path | Behavior |
|---|---|---|
| POST | `/webhook-subscriptions` | Body `{"endpoint":"https://example.org/hooks"}`. Returns ID and a one-time signing key. |
| GET | `/webhook-subscriptions` | Active destinations without signing keys |
| DELETE | `/webhook-subscriptions/{id}` | Disable a destination and stop pending deliveries |
| GET | `/webhook-deliveries` | Latest 50 records with status and attempt counts |
| POST | `/webhook-deliveries/{id}/replay` | Restart a failed delivery for an active subscription |

Owner JWTs are required. Send a UUID in `Idempotency-Key` on POST. The console
provides these controls under **Bookings > Reports and usage**. Each destination
receives confirmations, failures, cancellations, refunds, valid check-ins and
waitlist joins, offers, acceptances and expirations occurring after subscription.
The event envelope excludes guest addresses, offer tokens and payment details.

The `Spotlock-Signature` header contains `t=<unix seconds>,v1=<hex digest>`.
Compute HMAC-SHA256 using the issued signing key as UTF-8 text and the timestamp,
a period and the exact JSON body bytes as input. Check timestamp freshness and
compare signatures in constant time. Deduplicate on `eventId`. Return 2xx for
success. Other responses and transport failures retry after 10 seconds, doubling
up to 2,560 seconds for a maximum of 24 hours. A crash after receipt can cause
a duplicate. Replay starts a new window with the original event ID.
