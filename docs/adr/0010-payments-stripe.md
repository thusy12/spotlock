# ADR-0010: Payments with Stripe Connect in test mode

- Status: Accepted
- Date: 2026-11-15

## Context
Businesses must be paid directly, and the demo must never move real money.

## Decision
Stripe PaymentIntents with Connect (each tenant a connected account) in **test mode**. Confirmation via verified
webhooks, processed idempotently. Platform fee recorded on each order. Free offerings bypass payment. Local
development uses the Stripe CLI to forward webhooks.

## Consequences
- \+ Real-world integration pattern at $0; switching to live is keys plus account activation.
- − Live mode later needs business verification, terms, refund and chargeback policies.
