# 11 — New machine setup

Checklist for the personal machine where Spotlock will be built. Use personal accounts only (not employer
accounts or equipment). The exact steps taken, with problems and fixes, are in `14-setup-runbook.md`.

## 1. Install

| Tool | Version | Check |
|---|---|---|
| Git | latest | `git --version` |
| JDK | 21 LTS | `java -version` |
| Maven | 3.9+ (or use the Maven wrapper added in phase 1) | `mvn -v` |
| Node.js | 22 LTS or newer + npm | `node -v` |
| Docker Desktop (or Docker Engine + Compose v2) | latest | `docker compose version` |
| IDE | IntelliJ IDEA Community or VS Code (Java + Spring extensions) | — |
| k6 | latest | `k6 version` |
| Stripe CLI | latest | `stripe version` |
| Terraform or OpenTofu | latest | `terraform -version` |
| Claude Code | latest | `claude --version` |

Machine: 16 GB RAM recommended (full stack ~5–6 GB); 8 GB works with Compose profiles (run subsets).

## 2. Accounts (all free)

| Account | Why | Note |
|---|---|---|
| GitHub (personal) | Repo, Actions, GHCR | Public repo → free CI minutes + Sonar |
| SonarQube Cloud | Code quality | Sign in with GitHub |
| Stripe | Payments in **test mode** | Never activate live payments for the demo |
| Cloudflare | DNS, Pages, R2, WAF | Free plan |
| Oracle Cloud | Always Free ARM VM for the live demo | Card needed for verification; set budget alerts |
| DuckDNS (or own domain later) | Free subdomain | — |
| Anthropic Console (optional) | BYOK testing of assistant | Set a low monthly spend limit |
| AWS (later, phase 8) | One-off Terraform showcase | Budget alert $5 before anything else |

## 3. Bring the docs over

Copy this repository folder (or the zip) to the new machine, then:

1. Create an empty **public** GitHub repo named `spotlock`.
2. `git init`, commit the docs, push.
3. Open the folder in Claude Code; it reads `CLAUDE.md` automatically.
4. Suggested first prompt: *"Read CLAUDE.md and docs/. Summarise the plan for phase 1 and list open questions.
   Don't write code until I say start."*

## 4. Repository settings

- Branch protection on `main`: PR required, CI must pass.
- Dependabot (Maven, npm, GitHub Actions, Docker).
- Secrets (later): `STRIPE_TEST_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `DEPLOY_SSH_KEY`, `DEPLOY_HOST`,
  `SONAR_TOKEN`. Never commit them.

## 5. Ready check

- [ ] All tools installed and versions verified
- [ ] Docker runs `hello-world`
- [ ] GitHub repo created and docs pushed
- [ ] Stripe test keys available (stored only locally / GitHub Secrets)
- [ ] Budget alerts set on any account with a card
