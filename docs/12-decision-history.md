# 12 — Decision history

How Spotlock was chosen, so future sessions (human or AI) don't re-open settled questions.

## Owner's goals and context

- Software engineer (Java/Spring background, support/implementation experience with enterprise retail software)
  building a portfolio project to apply for tech jobs in **Germany and globally**.
- Wants to learn and show: Java, Spring Boot, React, microservices, AWS, OAuth2/JWT, CI/CD, MCP, AI agents,
  API integrations, TDD and other modern, interview-relevant tech.
- Wants it finished reasonably soon (8–10 weeks part-time).
- Wants **zero cost now**, but the product should be able to grow into a paid, scaled product later.
- Preference: settle idea, architecture and costs before writing code; build phase by phase on explicit go.
- Will build on a personal machine with personal accounts (keeps the project clearly separate from employment).

## Ideas considered (chronological) and why not chosen

| Idea | Outcome | Reason |
|---|---|---|
| JobPilot — AI job-application copilot | Dropped | Job trackers are a common portfolio topic; owner wanted something more enterprise |
| German e-invoicing (XRechnung/ZUGFeRD) platform | Dropped | Owner preferred a globally relevant product, not Germany-specific |
| Invoxa — global accounts-payable automation | Paused | Strong B2B domain, but costs for AI and owner's interest moved to booking. Docs + an invoice-service prototype exist in a separate local folder |
| Incident-management copilot, contract lifecycle, expense management | Not chosen | Less product appeal for the owner |
| Pure event ticketing (flash sales) | Merged into Spotlock | Big-event ticketing is dominated by incumbents; flash-sale tech kept as a premium feature |
| Other products (log-analysis copilot, onboarding portal, supplier compliance, ERP add-ons) | Not chosen | Owner chose ticketing + scheduling |
| **Ticketing + scheduling → Spotlock** | **Chosen** | One engine for seats, timed slots, classes and rooms; strong engineering story (concurrency, spikes, sagas) and a sellable product angle (steady-revenue segments first) |

## Key decisions taken in discussion

| Decision | Detail | ADR |
|---|---|---|
| Name | Spotlock ("Every spot, booked once"); working name was Slotwise. Trademark/domain checks still to do | — |
| Microservices | Gateway + booking, order, notification, ai, waiting-room | 0001 |
| Zero cost | Ports/adapters; free adapters now; Claude only BYOK; Tribuo for ML | 0004, 0009 |
| Load balancing | Cloudflare → Caddy → gateway → Spring Cloud LoadBalancer; Kafka consumer groups | 0008 |
| Hosting | Oracle Always Free VM + Cloudflare Pages; AWS Terraform only for a one-off showcase | 0011 |
| Launch segments | Timed entry + classes first; seated events/flash sale in phase 6 | — |
| Payments | Stripe test mode with Connect structure | 0010 |

## Lessons from the earlier Invoxa prototype (applies here)

- Spring Boot 4 starter and package names changed (see CLAUDE.md).
- Enforce roles in the security filter chain: method-level `@PreAuthorize` ran after `@Valid` body validation and
  returned 400 instead of 403 to unauthorized callers.
- Use project-local Maven settings if the machine has corporate mirrors configured.
- Name integration tests `*IT` with failsafe; skip Testcontainers tests gracefully without Docker.

## Open questions

1. Trademark and domain availability for "Spotlock" (EUIPO, USPTO, WIPO; `.com/.app/.io`).
2. Exact Spring Cloud release train compatible with Spring Boot 4.1 at start time.
3. Oracle Always Free ARM capacity in the chosen region (fallback: small paid VM).
4. Which free email-API tier to use for the demo.
