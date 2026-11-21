# 14 — Setup runbook (what was actually done)

Step-by-step record of how the Spotlock environment was set up, with the problems hit on the way and their
fixes. `11-setup-new-machine.md` is the checklist; this file is the exact procedure, so the setup can be
repeated on another machine or by someone else.

Rules for this file:

- Never write secrets here: no keys, tokens, passwords, account names, personal emails or server IPs. Use
  placeholders such as `<vm-public-ip>`. Secrets live in a password manager.
- Add a section when a step is finished. Record the version you got and any problem plus its fix.
- Tools are installed **just in time** — only on the day a task needs them (see section 9).

Machine: personal Windows laptop (Windows 10 22H2), PowerShell unless stated. "Admin PowerShell" means
*Run as administrator*.

---

## 1. WSL 2 (needed by Docker Desktop)

Done: 21 Nov 2026. Result: WSL 3.0.5, default version 2.

1. Open **admin PowerShell**: Start → type `powershell` → right-click → *Run as administrator*.
2. Install WSL without a Linux distribution (Docker Desktop brings its own; saves ~500 MB):
   ```powershell
   wsl --install --no-distribution
   ```
3. Restart the whole machine (Start → Power → **Restart**, not Shut down).
4. Check in normal PowerShell:
   ```powershell
   wsl --version     # WSL version 2.x or newer
   wsl --status      # Default Version: 2
   ```

Problems and fixes:

| Symptom | Cause | Fix |
|---|---|---|
| Install stuck at `[ 0.0% ]` for a long time | Microsoft Store download stalls | `Ctrl+C`, then `wsl --install --no-distribution --web-download` (downloads from GitHub) |
| `wsl --update` / `wsl --version` only print the help text | Only the old built-in `wsl.exe` stub is present; real WSL package not installed yet | Use the `--web-download` command above |
| `Wsl/WSL_E_WSL_OPTIONAL_COMPONENT_REQUIRED` | Reboot not done yet | Restart the machine |
| Still stuck | — | Download `wsl.<version>.x64.msi` from https://github.com/microsoft/WSL/releases and run it |

Download size: ~200 MB.

## 2. Docker Desktop

Done: 21 Nov 2026. Result: Docker Desktop 4.99.0.

1. Normal PowerShell:
   ```powershell
   winget install Docker.DockerDesktop
   ```
   Accept the `msstore` source agreement with `Y` if asked. Download ~600 MB.
2. Sign out of Windows and back in (adds you to the `docker-users` group).
3. Start Docker Desktop. On the sign-in screen choose **Continue without signing in** / **Skip**. No account
   is needed (anonymous pulls are limited to ~100 per 6 h — enough).
4. Settings → General: **Use WSL 2 based engine** is ticked.
5. Wait until the tray icon says *Docker Desktop is running*, then check:
   ```powershell
   docker --version
   docker run hello-world    # prints "Hello from Docker!"
   ```

Problems and fixes:

| Symptom | Fix |
|---|---|
| `error during connect ... pipe/docker_engine` | Engine still starting, or Docker Desktop closed. Start it and wait |
| "Virtualization support not detected" | Enable VT-x / AMD-V in BIOS |

Note: Windows 10 is past standard support; Docker Desktop still ran on 22H2. If it ever refuses, the fallback is
Docker Engine inside a WSL distribution.

Disk: keep 20 GB free; Docker's WSL disk grows. Clean with `docker system prune`.

## 3. Java

Done: 21 Nov 2026. Result: Oracle JDK 21.0.2 kept (decision: stay on Java 21, not 25).

1. Check: `java -version` → `21.0.x`.
2. Check `JAVA_HOME` points at the JDK 21 folder:
   ```powershell
   echo $env:JAVA_HOME      # C:\Program Files\Java\jdk-21
   ```
   If empty, set it (use the real folder name from `dir "C:\Program Files\Java"`), then open a new window:
   ```powershell
   [Environment]::SetEnvironmentVariable("JAVA_HOME","C:\Program Files\Java\<folder>","User")
   ```

Notes:

- Oracle JDK 21 patches released after September 2026 are under a paid licence. Do not update the Oracle JDK;
  if a newer patch is ever needed, switch to Eclipse Temurin 21 (`winget install EclipseAdoptium.Temurin.21.JDK`,
  uninstall Oracle JDK, update `JAVA_HOME`).
- CI and Docker images use Temurin 21 regardless of the local JDK.
- Maven is not installed; the Maven wrapper (`mvnw`) arrives in phase 1.
- Spring Boot is not "installed" — Maven downloads it from `pom.xml` into `%USERPROFILE%\.m2\repository`.

## 4. Git and GitHub CLI

Done: 21 Nov 2026. Result: Git 2.41, GitHub CLI 2.105.0.

1. Check / install:
   ```powershell
   git --version                 # install if missing: winget install Git.Git
   winget install GitHub.cli
   ```
   Close **all** PowerShell windows and open a new one, then `gh --version` (two dashes).
2. Log in with the **personal** GitHub account:
   ```powershell
   gh auth login
   ```
   Answers: GitHub.com → HTTPS → Authenticate Git: Yes → Login with a web browser. Copy the one-time code,
   press Enter, paste it in the browser, authorise.
3. Check: `gh auth status` → *Logged in to github.com account <username>*.
4. Git identity, using GitHub's no-reply address so the personal email stays private
   (GitHub → Settings → Emails → *Keep my email addresses private*):
   ```powershell
   git config --global user.name  "<username>"
   git config --global user.email "<id>+<username>@users.noreply.github.com"
   ```

Optional: Git 2.41 is from 2023; `winget upgrade Git.Git` gets security fixes (for example CVE-2024-32002).

## 5. Repository

Done: 21 Nov 2026. Result: public repo `https://github.com/<username>/spotlock`, branch `main`.

1. Copy the docs folder to the laptop (USB or personal cloud — not employer storage).
2. **Before `git init`, check no parent folder is already a Git repo:**
   ```powershell
   cd <project-folder>
   git rev-parse --show-toplevel
   ```
   It must print `fatal: not a git repository`. If it prints a parent such as `C:/Users/<you>`, stop (see
   problems below).
3. Create the repo and check what Git sees:
   ```powershell
   git init
   git branch -M main
   git status     # only docs/, .gitignore, CLAUDE.md, README.md — no ../ paths, no .env, no keys
   ```
4. Commit and publish:
   ```powershell
   git add .
   git commit -m "docs: product, requirements, architecture, ADRs 0001-0012, execution plan"
   gh repo create spotlock --public --source . --push
   ```

Problems and fixes:

| Symptom | Cause | Fix |
|---|---|---|
| `git status` lists `../../../AppData/`, `ntuser.dat`, `Downloads/` … and "Permission denied" warnings | A stray empty repo existed in the home folder (`C:\Users\<you>\.git`), so Git treated the whole profile as one repo. **`git add .` would have published personal files.** | Confirm it has no commits (`git log --oneline -1` → "does not have any commits yet"), then `Remove-Item -Recurse -Force "$HOME\.git"` |
| Desktop path contains `OneDrive` | Windows OneDrive folder backup redirects Desktop/Documents | Accepted; projects outside OneDrive (for example `C:\Users\<you>\projects`) avoid sync conflicts with `.git`, `target/`, `node_modules/` |

Private links (claude.ai artifacts) were removed from `README.md` and `docs/10-ui-spec.md` — they do not open
for visitors of a public repo.

## 6. Oracle Cloud account

Done: 21 Nov 2026. Result: Free Tier account, home region Netherlands Northwest (Amsterdam).

1. Sign up at https://signup.cloud.oracle.com with a personal email.
   - **Country** = where you live (must match the card's billing address).
   - **Cloud account name** = the whole account ("tenancy"), not one project — pick a general name. It cannot
     be changed. Save it in the password manager; it is needed at login.
   - **Home region** is permanent and free ARM VMs exist only there. Chosen: Amsterdam (fast for European
     recruiters, usually more ARM capacity than Frankfurt).
   - Card verification only; stay on Free Tier — never click *Upgrade to Pay As You Go*.
2. You can start as soon as the "Get started now" email arrives; billing setup finishes in the background.
3. Log in at https://cloud.oracle.com (cloud account name → email → password).
4. **MFA**: set up at first login. Used a passkey. Add a second factor (authenticator app or backup codes) so a
   lost passkey does not lock you out.
5. Check the region name at the top right of the console.
6. **Budget alert**: ☰ → Billing & Cost Management → Budgets → Create Budget.
   - Name `zero-spend-alert`, compartment root, monthly, amount `1` USD.
   - Alert rule: Actual Spend, Percentage of Budget, `1` %, your email.

Rule: use only resources labelled **Always Free-eligible**. The 30-day trial credit is a safety net, not a
budget. Check Billing → Cost Analysis after 24 h: it must show $0.00.

## 7. SSH key (personal laptop)

Done: 21 Nov 2026.

```powershell
ssh-keygen -t ed25519 -C "spotlock-vm"       # Enter for default path; set a passphrase
type $HOME\.ssh\id_ed25519.pub               # public key: ssh-ed25519 AAAA... spotlock-vm
```

- `id_ed25519.pub` is public and safe to paste into Oracle. `id_ed25519` (no extension) is private — never
  share or commit it.
- If SSH logs in without asking for a passphrase, the key has none. Add one:
  `ssh-keygen -p -f $HOME\.ssh\id_ed25519`.
- Copy the public key to the clipboard: `Get-Content $HOME\.ssh\id_ed25519.pub | Set-Clipboard`.

## 8. Oracle VM

Done: 21 Nov 2026. Result: `spotlock`, VM.Standard.A1.Flex 4 OCPU / 24 GB, Ubuntu 24.04.5 aarch64, 44 GB boot
volume.

1. ☰ → Compute → Instances → **Create instance**.
2. Name `spotlock`. Image: **Canonical Ubuntu 24.04** (not Minimal).
3. Shape: Ampere → **VM.Standard.A1.Flex**, 4 OCPU, 24 GB. Must show *Always Free-eligible*.
4. Networking: create new VCN and new **public** subnet.
5. SSH keys: **Paste public keys** → paste `id_ed25519.pub`. Do not let Oracle generate a key.
6. Boot volume: default size (free limit 200 GB in total), performance **Balanced (10 VPU)**.
7. Create. If "Out of host capacity": change the availability domain (AD-1/2/3) or retry later.

Problems and fixes:

| Symptom | Fix |
|---|---|
| *Public IPv4 address* toggle greyed out ("No") | Create without it. Then instance → Networking → VNIC → IP administration → ⋮ on the primary IP → Edit → **Ephemeral public IP** → Update |
| Cost estimate shows ~$2.76/month for the boot volume | Estimator shows list price and ignores Always Free. Real cost $0 with default size and Balanced performance. Budget alert is the safety net |
| Checkbox next to a route rule is unticked | Row selection only; the rule is active |

9. Check the subnet's route table has `0.0.0.0/0 → Internet Gateway`.
10. Open web ports: subnet → Security → Default Security List → **Add Ingress Rules**:
    `0.0.0.0/0`, TCP, port `80`; and `0.0.0.0/0`, TCP, port `443`. Port 22 is open by default.
11. Find the public IP: Compute → Instances → *Public IP* column. Save it in the password manager.
12. Connect from the laptop:
    ```powershell
    ssh ubuntu@<vm-public-ip>      # type "yes" the first time
    ```
13. Inside the VM, apply updates and reboot:
    ```bash
    sudo apt update && sudo apt upgrade -y     # Enter on the "restart services" screen
    free -h && nproc                           # ~23 Gi, 4
    sudo reboot
    ```
    Reconnect after a minute to confirm, then `exit`.

Notes for deploy day (20 Dec):

- Oracle's Ubuntu image has its own firewall (iptables) that blocks 80/443 inside the VM. Open them then.
- Oracle may reclaim Always Free VMs that stay almost idle for 7 days. If it is stopped, start it again.
- Nothing else is installed on the VM until deploy day.

## 9. Stripe

Done: 21 Nov 2026. Result: existing personal Stripe account, new sandbox `spotlock`.

1. Log in at https://dashboard.stripe.com/login (or reset the password).
2. Profile → **Two-step authentication** on. Make sure the account is personal, not an employer's.
3. Account name (top left) → **Sandboxes** → **Create sandbox** → name `spotlock`. The banner shows
   *Sandbox: spotlock*. (Older UI without sandboxes: use the **Test mode** toggle.)
4. Keys are needed from Thu 10 Dec: inside the sandbox, Developers → API keys → `pk_test_...` and
   `sk_test_...` (Reveal). Test/sandbox keys can be revealed again later; if one leaks, use **Roll key**.
5. Only `pk_test_` / `sk_test_` keys are ever used. Never `sk_live_`. Keys go to `.env` (git-ignored) locally
   and GitHub Secrets in CI — never into the repo or a chat.

## 10. Still to do / install just in time

| When | What |
|---|---|
| Phase 0 (21 Nov) | Cloudflare account, DuckDNS subdomain → `<vm-public-ip>`, SonarQube Cloud import, branch protection on `main`, `dependabot.yml` |
| Mon 23 Nov | `winget install JetBrains.IntelliJIDEA.Community` (~900 MB) |
| Thu 10 Dec | `winget install Stripe.StripeCli` |
| Mon 14 Dec | `winget install OpenJS.NodeJS.LTS` |
| Sat 16 Jan | `winget install k6.k6` |
| Mon 25 Jan | `winget install Hashicorp.Terraform` |

Downloaded automatically later (no action): Docker images ~1.3 GB, Maven dependencies ~0.5 GB, npm packages
~0.4 GB.
