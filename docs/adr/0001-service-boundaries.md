# ADR-0001: Microservices along bounded contexts

- Status: Accepted
- Date: 2026-11-15

## Context
The project must demonstrate realistic microservices for a CV while staying buildable by one part-time developer
and cheap to run.

## Decision
Gateway plus five services: **booking** (catalogue, slots, holds, waitlist), **order** (checkout, payments,
tickets, check-in), **notification** (email, in-app, webhooks), **ai** (ML, assistant, MCP) and **waiting-room**
(flash-sale queue). Each owns its database. Shared code is limited to event schemas. Identity lives in Keycloak;
reporting stays in service read models until a separate analytics service is justified.

## Consequences
- \+ Clear ownership; independent scaling of hot paths (booking, gateway).
- \+ Each service can move to its own infrastructure later without code changes.
- − Cross-service flows need events and sagas (ADR-0002, ADR-0003).
- − More moving parts locally; mitigated by Docker Compose profiles.
