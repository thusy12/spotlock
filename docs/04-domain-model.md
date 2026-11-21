# 04 — Domain model

## Entities by service

### booking-service

| Entity | Key fields | Rules |
|---|---|---|
| **Tenant** | id, slug, name, country, currency, timeZone, plan, status | slug unique, URL-safe |
| **Venue** | id, tenantId, name, address, timeZone | timeZone is IANA (e.g. `Europe/Berlin`) |
| **Resource** | id, tenantId, venueId, type (ROOM, STAFF, ASSET), name | used by RESOURCE_HIRE / APPOINTMENT |
| **Offering** | id, tenantId, venueId, type, name, description, durationMinutes, capacity or seatMapId, priceTiers, maxPerOrder, cancellationPolicy, bookingOpensAt/ClosesBefore, status (DRAFT, PUBLISHED, ARCHIVED), waitlistEnabled, flashSaleEnabled | capacity > 0 unless seat map |
| **Schedule** | id, offeringId, rule (recurrence: days, times, interval, valid from/to), exceptions | generates slots in venue time zone |
| **Slot** | id, tenantId, offeringId, startsAt, endsAt (UTC), capacity, sold, held, status (OPEN, CLOSED, CANCELLED), version | invariant `sold + held ≤ capacity` |
| **SeatMap / Seat** | seatMapId, section, row, number, zone (price), accessible | — |
| **SeatState** | slotId, seatId, state (FREE, HELD, SOLD), holdId | unique (slotId, seatId) |
| **Hold** | id, tenantId, slotId, quantity or seatIds, customerRef, expiresAt, status (ACTIVE, CONVERTED, EXPIRED, RELEASED) | expires default 8 min |
| **WaitlistEntry** | id, slotId, customer contact, quantity, createdAt, status (WAITING, OFFERED, ACCEPTED, EXPIRED, REMOVED), offerExpiresAt | FIFO default |

### order-service

| Entity | Key fields | Rules |
|---|---|---|
| **Order** | id, tenantId, holdId, customer (name, email, phone), lines (tier, qty, unitPrice), fees, total, currency, status, paymentIntentId, idempotencyKey | prices snapshotted |
| **Payment** | id, orderId, provider, providerRef, amount, status (REQUIRES_ACTION, SUCCEEDED, FAILED, REFUNDED, PARTIALLY_REFUNDED) | — |
| **Refund** | id, orderId, amount, reason, policyApplied, requestedBy | ≤ paid amount |
| **Ticket** | id, orderId, slotId, seatId?, holderName, qrPayload (signed), status (VALID, USED, CANCELLED) | one per admitted person |
| **CheckIn** | ticketId, scannedAt, door, staffId, deviceId, result | first scan wins |

### notification-service

| Entity | Key fields |
|---|---|
| **Template** | tenantId?, type, locale, subject, body |
| **Notification** | id, tenantId, channel (EMAIL, IN_APP, SMS), recipient, type, status, attempts |
| **WebhookSubscription** | id, tenantId, url, events, secret, active |
| **WebhookDelivery** | id, subscriptionId, eventId, status, attempts, nextAttemptAt |

### ai-service

| Entity | Key fields |
|---|---|
| **Prediction** | id, tenantId, kind (NO_SHOW, DEMAND, WAITLIST_RANK, BOT_RISK), subjectId, score, reasons, modelVersion |
| **AiInteraction** | id, tenantId, port (ASSISTANT/PREDICTION), model, inputHash, output, humanDecision, createdAt |
| **TenantAiSettings** | tenantId, assistantEnabled, encrypted BYOK key reference |

### waiting-room-service

| Entity | Key fields |
|---|---|
| **Sale** | id, tenantId, offeringId, opensAt, admissionRatePerMinute, maxPerPerson, status |
| **QueueEntry** | saleId, visitorId, position, joinedAt, admittedAt, riskScore |
| **AdmissionToken** | signed JWT-like token: saleId, visitorId, expiresAt |

## State machines

**Hold**: `ACTIVE → CONVERTED` (order confirmed) · `ACTIVE → EXPIRED` (timer) · `ACTIVE → RELEASED` (customer
abandons or payment failed). Terminal: CONVERTED, EXPIRED, RELEASED.

**Order**: `PENDING_PAYMENT → CONFIRMED` · `PENDING_PAYMENT → FAILED | EXPIRED` · `CONFIRMED → CANCELLED`
(+ refund per policy) · `CONFIRMED → PARTIALLY_REFUNDED`.

**Ticket**: `VALID → USED` (scan) · `VALID → CANCELLED` (order cancelled).

**WaitlistEntry**: `WAITING → OFFERED → ACCEPTED | EXPIRED`; `EXPIRED` returns capacity to the next entry;
`WAITING → REMOVED`.

**Slot**: `OPEN ⇄ CLOSED` (booking window) · `OPEN/CLOSED → CANCELLED` (all orders cancelled + refunded).

## Invariants (must have tests)

1. `slot.sold + slot.held ≤ slot.capacity` at all times.
2. A seat has at most one ACTIVE hold or one SOLD state per slot.
3. An order is CONFIRMED only with a SUCCEEDED payment (or free offering).
4. Tickets count = admitted quantity of the confirmed order.
5. A ticket is checked in at most once (subsequent scans → ALREADY_USED).
6. Refund total ≤ amount paid.
7. All tenant-owned rows carry `tenant_id`; no cross-tenant reference.

## Cancellation policy model

`{ freeUntilHoursBefore: 48, partialRefundPercent: 50, partialUntilHoursBefore: 24, noRefundAfter: true }`
evaluated in the venue time zone at cancellation time.

## Glossary

| Term | Meaning |
|---|---|
| Tenant | A business using Spotlock |
| Offering | Something bookable (event, class, timed entry, resource) |
| Slot | One occurrence of an offering at a time, with capacity |
| Hold | Temporary reservation with an expiry |
| Capacity | Number of people/spots in a slot |
| Waitlist offer | Time-limited invitation to book a freed spot |
| Admission token | Signed pass from the waiting room allowing a visitor to book |
| No-show | Confirmed booking where nobody checked in |
| Refill rate | Share of freed spots re-booked before the session |
| BYOK | Bring your own key: AI features use an API key the owner/tenant supplies |
