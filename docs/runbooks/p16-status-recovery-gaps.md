# P16: status and recovery documentation gaps

Scope: map documented status and recovery steps to the scripts that exist and to open owner decisions. This page describes what exists. It promises no RTO, RPO, uptime or availability. Checked at base 5214294 (docs and code only; nothing was run).

## Summary

Operational docs exist, but they are thin and mostly describe a legacy staging environment that was never provisioned (`docs/runbook-staging.md:3`). There is no backup, restore or incident runbook. The only recovery script wipes a staging database. The AWS lab environment, which is the stated target, has no runbook yet (`docs/runbook-staging.md:3`).

## Mapping

| # | Documented step (file:line) | Relies on (exists?) | Doc vs script | Gap or owner decision |
|---|---|---|---|---|
| 1 | Liveness: `GET /actuator/health` expects `{"status":"UP"}` (`docs/runbook-staging.md:69`, `DEPLOY.md:318-322`) | Actuator, health only, no details (`backend/src/main/resources/application.properties:23,25`). Yes | Agree | None for the endpoint. Docs never say what watches it or who reads it |
| 2 | Container health: image `HEALTHCHECK` on `/actuator/health` (`DEPLOY.md:326`) | `backend/Dockerfile:39-40`. Yes | Agree | Compose has `healthcheck` for `postgres` (`docker-compose.yml:16`) and `redis` (`:27`) but none for `backend`, and no `restart:` policy. DEPLOY.md:324 is accurate but could be read as covering backend |
| 3 | Alternate readiness: `/auth/me` returns 401 when up (`DEPLOY.md:311-315`) | Endpoint exists (not re-verified) | Overlaps step 1 | Two readiness checks documented; pick one as canonical |
| 4 | Deep check: `/_health/deep`, admin cookie, per-component status (`docs/runbook-staging.md:72-74`, `:106`) | `DeepHealthController.java`, ADMIN-only at `SecurityConfig.java:109`. Yes | Agree. Components are db, redis, mail, stripe (`DeepHealthController.java:20`) | Mail health is disabled in actuator (`application.properties:26`) but deep check still reports mail; fine, but undocumented |
| 5 | "If Redis is DOWN, the seat-hold module will degrade" (`docs/runbook-staging.md:108`) | n/a | **Stale.** `CLAUDE.md` and the runbook's own note at `:3` say seat holds live in PostgreSQL; Redis backs the queue, rate limits and login throttling | Correct the line. Actual Redis-down behaviour is untested here (see Not verified) |
| 6 | Reset staging DB: `scripts/reset-staging.sh`, answer `reset` (`docs/runbook-staging.md:88-94`) | `scripts/reset-staging.sh:9-33`. Yes | Agree on guard (`staging` substring, `:16`) and prompt (`:22`) | Destructive, no backup step first. Guard is a substring match on the whole URL, not on the host. Doc says "nothing in it that matters" (`:112`); owner must confirm that holds |
| 7 | After reset, restart backend so Flyway re-applies (`docs/runbook-staging.md:98`) | Flyway on startup (`CLAUDE.md`). Script prints same advice (`reset-staging.sh:35`) | Agree, but script text says "V1..V29" (`:35`) while later migrations exist (V46 per `CLAUDE.md`) | Stale version range in script message |
| 8 | After reset, run `scripts/demo-seed.sh` against staging (`reset-staging.sh:38-39`) | `scripts/demo-seed.sh` exists | **Conflict.** Runbook says never run it against staging (`docs/runbook-staging.md:77-82`); `DEPLOY.md:166` says it refuses remote APIs | Fix the script's closing message. Doc points to DEPLOY.md "Accounts and the first admin" (anchor not re-checked) |
| 9 | "If you cannot identify the cause within 15 minutes, reset" (`docs/runbook-staging.md:112`) | Step 6 script | Agree | The 15-minute figure is a working rule for staging only, not a target. Not valid for any environment that holds real data |
| 10 | Rollback app: redeploy previous image (`docs/runbooks/cap-queue-rollout.md:106`) | No deploy automation: "There is no auto-deploy step" (`DEPLOY.md:341`) | Agree (manual) | No documented way to find or redeploy the previous image; only cap-queue feature covered |
| 11 | Rollback schema: forward migration only in prod (`DEPLOY.md:381-389`) | Flyway. Dev undo steps are manual SQL | Agree | No procedure to recover data after a bad migration |
| 12 | Stripe webhook failure alerting via `STRIPE_WEBHOOK_FAILURE` log marker (`DEPLOY.md:367-374`) | Log line and Micrometer counter exist per doc; counter not exposed over HTTP | Not re-verified in code | Doc says "point log-based alerting at that marker", but no alert is defined anywhere in the repo. Owner: who receives it |
| 13 | Backup and DR: roadmap lists "RDS PITR restore drill" with recorded counts and time (`STRATEGIC_ROADMAP.md:92,218`); 7-day automated backups (`:201`) | No restore script found under `scripts/`, `infra/` or `.github/workflows/` (searched for restore, drill, pg_dump) | Doc is a plan, not a procedure | **Missing.** No backup, restore or DR runbook, no drill script, no recorded drill |
| 14 | Lab cost control and teardown (`docs/infra/teardown-design.md`, `infra/teardown/README.md`) | `.github/workflows/lab-teardown.yml:10-11` (hourly cron plus manual), `lab-apply.yml`, `infra/teardown/*.py`, reaper in `infra/bootstrap/reaper.tf` | Out of scope for app recovery | This is cost cleanup, not recovery. It deletes resources, and the roadmap says no final snapshot (`STRATEGIC_ROADMAP.md:207,286`) |
| 15 | Paging and alerts | `infra/bootstrap/alerts.tf:5-48`: SNS email topic, alarms for the reaper only | n/a | No alarm covers the application, database or Redis. No on-call or paging definition found |
| 16 | Incident response, status page | None found. Status page marked CANCELLED (`STRATEGIC_ROADMAP.md:93`), later listed as P1 (`:1200`) | Roadmap contradicts itself | **Missing.** Owner must decide |
| 17 | Local recovery: `docker compose up` re-run after Redis failure (`DEPLOY.md:353-354`) | `docker-compose.yml` | Agree | Dev only. Data lives in named volume `fairtix-db-data` (`docker-compose.yml:15,74`); no documented backup of it |

## Owner decisions needed

1. Is `docs/runbook-staging.md` (Railway, Neon, Upstash, Netlify) retired or kept? Its own header says optional and legacy.
2. Which readiness endpoint is canonical (`/actuator/health` or `/auth/me`)?
3. Backup frequency, retention period and storage location, once a real database exists. The roadmap states 7-day automated backups for the lab only.
4. Who owns a restore drill, how often it runs, and what gets recorded.
5. Who is alerted, by what channel, for application, database, Redis and Stripe-webhook failures. Today only the lab reaper has alarms.
6. Whether a status page and an incident process are wanted (roadmap says both cancelled and P1).
7. Whether `reset-staging.sh` should require a backup or a stricter host check.
8. Whether the L3 AWS environment gets its own runbooks under `docs/runbooks/` as the staging runbook promises (`:3`).

## Not verified

- Nothing was executed: no script run, no endpoint called, no workflow triggered.
- Behaviour when Redis or PostgreSQL is down (row 5) was not tested.
- Whether the `Accounts and the first admin` anchor in `DEPLOY.md` resolves.
- The `STRIPE_WEBHOOK_FAILURE` marker and counter were read from docs only.
- Whether `/auth/me` returns 401 unauthenticated.
- Workflows `ci.yml`, `infra.yml` and `lab-apply.yml` were only searched for restore or drill terms, not read in full.
- Any hosted environment (Railway, AWS) state; none was reachable from the repo.
