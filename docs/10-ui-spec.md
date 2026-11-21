# 10 — UI specification

Reference mockup (earlier working name "Slotwise"): https://claude.ai/artifact/7jHUkFjZZj6jeLCDRNCKXX
Look: teal primary (`#0F766E`, dark `#134E4A`), amber accent (`#F59E0B`), stone neutrals; Inter body,
Space Grotesk headings. WCAG 2.2 AA; touch targets ≥ 44 px.

## Apps

| App | Users | Form |
|---|---|---|
| Booking widget | Customers on a tenant's website | Web component, mobile-first |
| Customer app | Customers (my bookings, tickets, waitlist offers) | Responsive web |
| Business console | Owner, manager, staff | Responsive web, desktop-first |
| Staff scanner | Door staff | PWA, phone, offline-capable |
| Waiting room | Customers during flash sales | Lightweight page |

## Customer flow (widget, phone)

| Step | Screen | Elements | Behaviour |
|---|---|---|---|
| 1 | Choose offering | Cards: type label, name, meta (duration, capacity, price), "high demand" badge | Seated event with flash sale → waiting room |
| 2 | Pick a time | Date selector, slot list with "N left"; full slots show "Full · join waitlist" | Live remaining counts |
| 2b | Waiting room | Position, progress bar, ETA, "don't refresh" note | Admitted → seat picker |
| 2c | Seat picker | Stage, seat grid with zones, legend (free/yours/taken), max per order, total | Seats update live (SSE); accessible list alternative |
| 3 | Hold + details | Countdown (8 min), summary, name, email, optional phone, marketing consent unchecked | Expiry returns to step 2 with message |
| 4 | Payment | Order summary, fees, Stripe card element (test card hint in demo) | Idempotent submit; error states |
| 5 | Confirmation | Success message, QR ticket(s), booking reference, add to calendar, manage booking link | Email sent |
| — | Manage booking | Cancel (shows refund per policy), resend ticket | Policy text visible before confirm |
| — | Waitlist offer | Offer details, expiry countdown, accept → step 3 | Expired → friendly message |

## Business console (desktop)

| Screen | Content | Actions |
|---|---|---|
| Today | KPIs (bookings today, occupancy, no-show risk count, waitlist count), AI suggestion banner, today's schedule with fill bars and type chips | Add suggested session; open session |
| Schedule | Week grid by day, session cards coloured by offering type with occupancy | Open slot, change capacity, cancel session |
| Offerings | Cards per offering with type, schedule summary, price, policy | Create/edit offering, schedule editor, seat map editor |
| Bookings | Table: customer, offering, when, qty, status, actions; filters and search | Cancel with refund choice, resend ticket, walk-in |
| Waitlist & AI | Waitlist per full slot with ML ranking and reasons; no-show risk list | Offer spots, send confirm-or-release reminders |
| Flash sale | Waiting-room switch, admission rate, max per person, live stats (waiting, admitted, sold, bots blocked), live seat map | Start/pause sale |
| Reports | Occupancy, revenue, no-show and refill rates, CSV export | Export |
| Settings | Tenant profile, branding, team & roles, policies, webhooks, API tokens, AI settings (BYOK), plan | — |
| Ask Claude | MCP explanation + connection instructions; BYOK chat when configured | — |

## Staff scanner (phone, dark UI)

Header with event and live "checked in / capacity" count; camera viewfinder; result card:
green **Welcome in** (name, seats, ref), red **Already used** (time, door), amber **Wrong event**, grey
**Invalid**; offline indicator and last sync time; manual search by name/ref.

## Empty, loading and error states

Every list has an empty state with a next action; skeleton loaders; Problem Details messages mapped to friendly
text; offline banner in scanner; hold expiry and payment failure have dedicated recovery screens.
