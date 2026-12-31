# 06 — Release, Branching & Deployment Runbook

Production release architecture for `ims-core-management` (Java 21 / Spring Boot 3.5 on Azure VPS), aligned with `ims-portal` (Vercel).

---

## 1. Branching & Deployment Flow

```text
feature/*, fix/* ──(Squash & Merge PR)──► main (Staging / Integration)
                                            │
                              (Merge Commit PR ONLY)
                                            ▼
hotfix/* ──────────(Merge Commit PR)────► release ──► Azure VPS (Production)
                                            │
                       ┌────────────────────┼────────────────────┐
                       ▼                    ▼                    ▼
             Builds & deploys JAR   Auto-tags vX.Y.Z &   If hotfix detected:
               to Azure VPS        creates GH Release   Auto-opens release → main
```

| Branch | Purpose | Merge Method Allowed | Automation |
| :--- | :--- | :--- | :--- |
| `feature/*`, `fix/*` | Feature / bugfix work | — | `ci` runs ArchUnit + Testcontainers + JAR package check |
| `main` | Integration / Staging | **Squash & Merge** (for features/fixes) + **Merge Commit** (only for `release` → `main` hotfix sync) | `ci` runs full verification suite |
| `release` | Production | **Merge Commit ONLY** *(never Squash or Rebase)* | `deploy-prod.yml` deploys to Azure VPS, then tags `vX.Y.Z` & syncs hotfixes |

---

## 2. One-Time GitHub Setup (`Exion-Labs/ims-core-management`)

1. **`Settings → General → Pull Requests`:**
   - Enable **Allow merge commits** and **Allow squash merging** (disable **Allow rebase merging**).
   - Enable **Automatically delete head branches**.
2. **`Settings → Actions → General → Workflow permissions`:**
   - Check **Allow GitHub Actions to create and approve pull requests**.
3. **`Settings → Environments → production` (or `Settings → Secrets and variables → Actions`):**
   - **SSH / VPS Secrets:** `VPS_HOST`, `VPS_USER`, `VPS_SSH_KEY`
   - **Required App Secrets:** `DB_PASSWORD`, `IMS_JWT_SECRET`, `IMS_PROXY_SECRET`, `IMS_PLATFORM_ADMIN_PASSWORD`
   - **Optional S3 / App Secrets & Variables:** `IMS_PLATFORM_ADMIN_EMAIL`, `IMS_S3_ENDPOINT`, `IMS_S3_REGION`, `IMS_S3_BUCKET`, `IMS_S3_ACCESS_KEY`, `IMS_S3_SECRET_KEY`, `DB_URL`, `DB_USER`, `POSTGRES_DB`, `PORT`, `IMS_SIGNUP_ENABLED`
   - **Email (required for invitations and password resets):** `SMTP_PASSWORD` (secret) and `IMS_PORTAL_BASE_URL`. Optional overrides: `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_AUTH`, `SMTP_STARTTLS`, `IMS_MAIL_FROM`, `IMS_MAIL_FROM_NAME`, `IMS_MAIL_REPLY_TO`
   - *(Note: No `.env` file is stored on the VPS; `deploy-prod.yml` syncs `deploy/vps/*` and `scripts/seed_sample_data.sql` to `~/app/` and injects secrets directly into `docker compose` over SSH.)*
4. **`Settings → Rules → Rulesets → New branch ruleset` (`release`):**
   - **Target branch:** `release`
   - Check **Restrict deletions** and **Block force pushes**.
   - Check **Require a pull request before merging** → Required approvals: `1`, **Allowed merge methods: Merge commit ONLY**.
   - Check **Require status checks to pass** → add check `ci`.
5. **`Settings → Rules → Rulesets → New branch ruleset` (`main`):**
   - **Target branch:** `main`
   - Check **Restrict deletions** and **Block force pushes**.
   - Check **Require a pull request before merging** → Required approvals: `1`, **Allowed merge methods: Squash** and **Merge commit** *(use Squash for all feature/fix PRs; use Merge commit only when merging a `release` → `main` hotfix sync PR)*.
   - Check **Require status checks to pass** → add check `ci`.

---

## 3. Standard Operating Playbooks

### Playbook 1: Daily Feature & Fix PRs (`feature/*` → `main`)
1. Branch from `main`: `git checkout -b feature/my-change origin/main`.
2. Open a PR into `main` with a Conventional Commit title (`feat: ...`, `fix: ...`, `feat!: ...`).
3. Wait for `ci` (ArchUnit + Testcontainers PostgreSQL + JAR build) to turn green, then click **Squash and merge**.

### Playbook 2: Cutting a Production Release (`main` → `release`)
1. **Release Order:** Always release `ims-core-management` **before** `ims-portal` when a feature spans both repositories.
2. **Flyway Safety (Expand → Contract):** Keep schema migrations additive (add nullable columns / new tables / new API fields first; drop unused columns in a later release) so existing frontend traffic and JAR rollbacks never fail against the database schema.
3. Open PR `main` → `release`, review commits & migrations, and click **Create a merge commit**.
4. `deploy-prod.yml` builds and deploys the new JAR to Azure VPS, and once that deploy succeeds, automatically tags `vX.Y.Z` and publishes GitHub Release notes.
5. **Ignore** GitHub's `release is ahead of main` banner after normal releases (`0` file diffs).

### Playbook 3: Urgent Production Hotfix (`hotfix/*` → `release`)
- **If `main` has no unready features:** Merge the fix to `main` and cut a normal `main` → `release` PR.
- **If `main` has unready work:**
  1. Branch from `release`: `git checkout -b hotfix/urgent-fix origin/release`.
  2. Open PR `hotfix/urgent-fix` → `release` and merge with **Create a merge commit**.
  3. `deploy-prod.yml` deploys to Azure VPS immediately, tags a patch version, and **automatically opens a `release` → `main` PR**.
  4. Merge that `release` → `main` PR using **Create a merge commit** (not Squash).

### Playbook 4: Emergency Backend Rollback (1-Click Tag Redeploy)
1. Go to GitHub → **Actions → Build, Deploy & Release (Production) → Run workflow**.
2. Keep branch `main` selected in the dropdown, enter the previous healthy release tag in **`git_ref`** (e.g. `v0.1.0`), and click **Run workflow**.
3. GitHub Actions builds that exact tagged commit and redeploys its JAR to the Azure VPS without rewriting Git history.
   > **Note:** If the faulty release executed a destructive Flyway migration, restore/fix schema compatibility via a forward `hotfix/*` migration rather than rolling back the JAR alone.
