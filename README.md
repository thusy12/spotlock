# Spotlock

**Every spot, booked once.**

Spotlock is one booking engine for anything with limited capacity at a given time: concert seats, museum
timed entry, classes and workshops, appointments and room hire. Businesses set up what they offer, put a
"Book now" button on their website, customers book and pay, staff scan tickets at the door, and AI helps fill
empty spots and reduce no-shows. A flash-sale waiting room keeps the site up on huge on-sale days.

> Status: **specification only — no code yet.** Everything needed to start building is in [`docs/`](docs/).

## Goals

1. A portfolio project that demonstrates modern, enterprise-grade engineering (Java, Spring Boot microservices,
   Kafka, OAuth2/JWT, React, AI/ML + MCP, TDD, CI/CD, cloud).
2. Runs at **$0** today, with a live demo.
3. Designed so it can become a real product later: paid infrastructure is a configuration switch, not a rewrite.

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
| — | [ADRs](docs/adr/) | Architecture decision records |
| — | [CLAUDE.md](CLAUDE.md) | Context and rules for AI coding assistants |

Clickable UI mockup (private link, owner access): https://claude.ai/artifact/7jHUkFjZZj6jeLCDRNCKXX
(it still shows the earlier working name "Slotwise").
