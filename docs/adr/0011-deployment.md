# ADR-0011: Deployment on a free VM, AWS via Terraform later

- Status: Accepted
- Date: 2026-11-15

## Context
A live demo is needed for recruiters at $0. AWS managed services would cost roughly $100–150 per month.

## Decision
- Backend: Docker Compose on an Oracle Cloud Always Free ARM VM behind Caddy.
- Frontends: Cloudflare Pages. Cloudflare in front of everything.
- CI/CD: GitHub Actions builds images to GHCR and deploys over SSH with rolling restarts.
- AWS: Terraform (ECS Fargate, RDS, ElastiCache, ALB, S3, CloudFront) lives in the repo and is applied only
  briefly for a recorded showcase, then destroyed.

## Consequences
- \+ $0 live demo plus demonstrable AWS skills.
- − Single VM is not highly available; free-tier terms may change (fallback: small paid VM, ~$7–10/month).
