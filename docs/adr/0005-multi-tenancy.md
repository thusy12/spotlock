# ADR-0005: Multi-tenancy via JWT claim and row-level security

- Status: Accepted
- Date: 2026-11-15

## Context
Many businesses share one deployment. A missing filter in one query must not leak data across tenants.

## Decision
Shared schema per service with a `tenant_id` column.
- Staff requests take the tenant only from the validated JWT claim `tenant_id` (Keycloak mapper).
- Public requests resolve the tenant from the slug of the resource being booked.
- Every repository query filters by tenant; another tenant's ids return 404.
- Postgres row-level security policies, driven by a per-transaction setting, as defence in depth.

## Consequences
- \+ Cheap; one schema to migrate.
- − Requires discipline and tests for every query; RLS adds a per-transaction setting.
- Large tenants can later move to dedicated databases.
