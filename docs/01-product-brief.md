# 01 — Product brief

## One line

**Spotlock lets any place with limited space at set times sell every seat, slot and session from one tool —
and never sells the same spot twice.** Tagline: *Every spot, booked once.*

## The problem

| Pain | Today |
|---|---|
| Bookings everywhere | Phone calls, email, spreadsheets, separate tools for tickets, classes and room hire |
| Empty spots | No-shows; people who wanted the place are on no list and nobody calls them |
| Double bookings | Two people get the same seat or slot; staff sort it out at the door |
| Crashes on big days | Popular on-sales overload the site; fans give up; bots buy the stock |
| High fees, no data | Big platforms charge high fees and keep the customer relationship |

## Core insight

Concerts, museum time slots, gym classes, clinic appointments and room hire are the same problem:
**limited capacity at a given time**, with the same flow: *hold → pay → confirm → check in*.
One engine, configured per segment.

## Target customers (tenants)

| Segment | Examples | Booking type | Priority |
|---|---|---|---|
| Attractions | Museums, galleries, tours, zoos | Timed entry (capacity per slot) | **Launch segment** |
| Classes & workshops | Pottery, yoga, cooking, courses | Class (capacity, waitlist) | **Launch segment** |
| Venues & events | Comedy clubs, theatres, small concerts | Seated event (seat map), flash sale | Phase 2 of product |
| Spaces & appointments | Studios, rooms, 1:1 sessions | Resource hire / appointment | Later |

Start with steady-revenue segments (attractions, classes); flash-sale mode is the premium differentiator.

## Personas

| Persona | Goal |
|---|---|
| **Business owner / manager** | Set up offerings, see sales and occupancy, fill empty spots, get paid |
| **Staff (door / front desk)** | Scan tickets, handle walk-ins, see today's schedule |
| **Customer** | Find a time or seat, book and pay in under a minute, get a ticket, change or cancel easily |
| **Integrator / developer** | Use the API and webhooks to connect other systems |
| **Platform admin (owner of Spotlock)** | Operate the platform, onboard tenants, monitor health |

## Value proposition

- **One tool** for timed entry, classes, seated events and room hire.
- **Never double-books**, even under a stampede.
- **Survives big on-sale days** via a fair waiting room.
- **Fills empty spots**: waitlist auto-offer, no-show prediction, confirm-or-release reminders.
- **Own your customers**: export, fair fees, money paid directly to the business (Stripe Connect).
- **Embeddable**: a "Book now" widget on the business's own website.

## Competitors (positioning, not exhaustive)

| Area | Examples | Spotlock angle |
|---|---|---|
| Event ticketing | Eventbrite, DICE, Ticket Tailor, Ticketmaster | Lower fees, small venues, combined with classes/time slots |
| Attractions booking | FareHarbor, Bókun, Rezdy | Simpler, AI fill-rate tools, flash-sale mode |
| Classes | Mindbody, Glofox | Mixed-use venues (arts centres) in one tool |
| Appointments | Calendly, Acuity | Not the focus at launch |
| Waiting rooms | Queue-it, Cloudflare Waiting Room | Built in, no extra vendor |

## Business model (future; placeholders until validated)

- Free plan + small fee per booking ([PRICE]).
- Monthly plans for busier tenants ([PRICE]/month): more staff seats, lower fee, AI features.
- Premium add-ons: flash-sale waiting room, platform-provided AI, SMS/WhatsApp messages.
- AI and SMS only in paid plans so variable costs are covered by revenue.

## Scale story (non-technical)

1. **Small studio**: 3 classes a week, set up in 10 minutes, free plan.
2. **Busy arts centre**: gallery entry, classes, concerts, room hire, staff accounts — one schedule.
3. **Big on-sale day**: thousands of fans at 10:00; the waiting room admits them in groups; every seat sold once.

## Success metrics

| Metric | Why |
|---|---|
| Active tenants per week | Adoption |
| Bookings and gross booking value | Usage and revenue potential |
| Refill rate of cancelled spots | AI/waitlist value |
| No-show rate before/after | Core promise |
| Double bookings | Must be **0** (proven by load tests + reconciliation) |
| p95 booking latency, availability | Quality |

## Demo scenario (used across mockups, seed data and demo video)

**Riverside Arts Centre** (fictional), managed by Sam Lee, sells:

| Offering | Type | Setup |
|---|---|---|
| Gallery entry | Timed entry | Every 30 min, 40 per slot, adult €8 / child €4 |
| Pottery wheel basics | Class | Wed 18:00, Sat 10:00, Sun 14:00, 12 spots, €45, waitlist |
| Jazz Night: Blue Harbour Quartet | Seated event | 120 seats, €25–€40 by zone, max 4 per person, flash sale |
| Studio room | Resource hire | 1–4 h blocks, 30 min cleaning buffer, €30/h |

Storyline: pottery Saturday is full with 5 waiting → Lena cancels 2 spots → AI ranks the waitlist → Mei and
Carlos get offers and accept → class full again. AI suggests an extra 16:00 session. Jazz Night on-sale: 3,412
people in the waiting room, 200 admitted per minute, bots blocked, 0 double bookings. Staff scanner catches a
screenshot copy of a ticket. Manager asks Claude (via MCP) "How full are we this weekend?".

## Non-goals (for now)

Full ERP/CRM, marketing email campaigns, reserved-seat resale marketplace, native mobile apps (PWA instead),
real money movement in the demo (Stripe test mode only).
