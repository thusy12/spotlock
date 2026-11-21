# ADR-0012: Identity with Keycloak

- Status: Accepted
- Date: 2026-11-15

## Context
Owners, staff and customers need secure login, roles and a tenant claim; services need token validation;
integrators need API tokens.

## Decision
Keycloak (OIDC/OAuth2):
- Authorization Code + PKCE for web apps; JWT access tokens validated by every service.
- `tenant_id` claim via protocol mapper; realm roles `OWNER`, `MANAGER`, `STAFF`, `CUSTOMER`.
- Client credentials for service-to-service calls.
- Tenant API tokens (for MCP and server integrations) issued and revoked by Spotlock.
- Realm configuration kept as code (realm export in `infra/`).

## Consequences
- \+ Standard, free, widely used in Java teams (good CV value).
- − Needs ~0.6 GB RAM and careful realm configuration.
