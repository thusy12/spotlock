# ADR-0009: AI and ML approach with guardrails

- Status: Accepted
- Date: 2026-11-15

## Context
AI features must add real value (fewer no-shows, fuller sessions) without paid API costs and without risking wrong
money or booking actions.

## Decision
- **Predictions** (no-show risk, demand, waitlist ranking, bot risk): Tribuo models trained in-process on tenant
  history — free and explainable (top reasons shown).
- **Assistant** (drafts, explanations): Claude via the official Anthropic Java SDK behind `AssistantPort`, only
  with a key the owner or tenant provides (BYOK); disabled otherwise. Default model: the current most capable
  Claude model; cheaper models only as a deliberate owner choice.
- **MCP server**: read-only, tenant-scoped tools so users connect their own Claude apps at no cost to Spotlock.
- **Guardrails**: AI never refunds, cancels or charges; every suggestion needs a human click; every AI/ML output is
  logged (model, version, input hash, output, human decision); tests use recorded responses, never real APIs.

## Consequences
- \+ $0 AI story with real business value; safe by design.
- − Assistant features are limited in the public demo; platform-key AI becomes a paid-plan feature later.
