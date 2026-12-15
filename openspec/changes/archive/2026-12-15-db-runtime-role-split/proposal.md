## Why

The main API runs as the role that owns every table and runs Flyway: `postgres` on staging, through `DB_URL` / `DB_USER` / `DB_PASSWORD` and `RUN_FLYWAY_ON_STARTUP` (#657). V43 (#546) makes `admin_actions_log` reject UPDATE, DELETE and TRUNCATE for every role, but the owner can still switch the guard off:

- **DDL.** `ALTER TABLE … DISABLE TRIGGER`, `DROP TRIGGER`, `CREATE OR REPLACE FUNCTION`, or a rewriting `ALTER COLUMN … TYPE … USING`.
- **`SET session_replication_role = replica`.** Supabase's `supautils` allows this to `postgres` (found in the #546 staging smoke, issue comment 2026-12-11). In that mode ordinary triggers do not fire.

Only a source scan stops application code from issuing either. A SQL injection or a hijacked runtime path holds the keys. `openspec/project.md` § Coding Conventions already names the target: separate `main_app` and migrator roles, "DDL only via `flyway_migrator`".

## What Changes

- **Migration V47** (`V47__main_app_runtime_role.sql`) creates the runtime role `main_app` (NOLOGIN, no password in the migration) when it is absent. It grants the role:
  - DML on every table the migrating role owns in `public`;
  - SELECT on its views;
  - EXECUTE on its routines in `public`;
  - USAGE on schema `public`.
  - Exceptions: `admin_actions_log` gets SELECT and INSERT only (UPDATE, DELETE and TRUNCATE are revoked); `flyway_schema_history` gets nothing.

  It also sets the migrating role's default privileges in `public`, so tables, sequences and functions created by later migrations are granted automatically. Idempotent.
- **The main API pool connects as `main_app`.**
  - It is built from the new `main-app-db-connection-string` secret (`MAIN_APP_DB_CONNECTION_STRING`, a libpq URI parsed by the existing `DbConfig.fromPostgresUri`).
  - It is required in every environment except local dev/test, which fall back to `DB_*` with a WARN. This is the same rule and shape as the `admin_app` pool (#546).
- **Flyway leaves the serving process.**
  - `DB_URL` / `DB_USER` / `DB_PASSWORD` become the migrator (table owner) credentials.
  - The image gains a `migrate` argument (`/app/bin/ktor migrate`): it runs Flyway validate-first, repairs and retries only a FAILED migration (alone or with pending ones), fails on checksum drift even next to a FAILED row, then exits.
  - `deploy-staging.yml` runs that as a Cloud Run Job (`nearyou-migrate-staging`) before `gcloud run deploy`. The service no longer binds `DB_*` or `RUN_FLYWAY_ON_STARTUP`, so the owner password is not in the serving container. The job runs as its own SA, `nearyou-migrate-staging`, the only SA that may read the owner slots (design D8).
  - `RUN_FLYWAY_ON_STARTUP` stays as a local verification switch and now runs on the migrator config, never the main pool.
- **The migrator stays `postgres` on Supabase.** On Supabase, `flyway_migrator` is the logical name for the `staging-db-*` / `db-*` slots.
  - `supautils` grants policy and trigger management on `realtime.messages` to `postgres` only, so a separate owner could not maintain V45's realtime policy.
  - Moving ownership of about 45 live objects would buy nothing: whichever role migrates holds DDL.
- **Staging provisioning script** `dev/scripts/provision-main-app-staging.sh` (operator-run, idempotent):
  - creates the password slot if it is absent (random, piped);
  - writes the connection-string slot through a pipe (never printed, in argv or on disk);
  - grants the runtime SA `secretAccessor`;
  - sets `main_app` LOGIN + password through a one-shot Cloud Run Job.
- **The CI backend lane runs the suites as `main_app`.**
  - `ci.yml` sets `DB_USER=main_app` and `DB_MIGRATOR_USER=postgres`.
  - The test bootstrap runs Flyway as the migrator and gives the local `main_app` LOGIN.
  - Suites that test schema or owner behaviour use a migrator connection: migration smoke tests, realtime RLS run as `authenticated`, role provisioning, and the audit-log cleanup bypass. Everything else runs with the runtime role's privileges.
- **Docs:**
  - docs/04 § Database Role Separation (the shipped mapping; the stale "`main_app` cannot read `encrypted_metadata`" line now matches docs/07);
  - docs/05 § Supabase API roles (V44 limits);
  - docs/07 § Data Access Pattern (DDL and replica bypasses closed for the runtime);
  - docs/10 (slots);
  - docs/13 (test lane + local recipe);
  - docs/04 § the staging cold-start caveat;
  - `openspec/project.md` § Coding Conventions;
  - the V44 header note stays (checksum-immutable), with docs/05 carrying the update.

## Capabilities

### New Capabilities

- `database-role-separation`: the `main_app` runtime role (V47 grants), the main pool connecting as it, Flyway under migrator credentials outside the serving process, the test lane running as `main_app`, staging provisioning, and production provisioning as an explicit deferral.

### Modified Capabilities

- `admin-schema`: the "append-only for every database role" requirement no longer says the main API role owns the table and keeps the DDL and replica bypasses. The owner is now the migrator; the runtime `main_app` holds neither bypass.
- `backend-bootstrap`: the Koin `DataSource` is the `main_app` pool (the `main-app-db-connection-string` slot), with the `DB_*` fallback only in local dev/test.

## Impact

- **Schema:** `V47__main_app_runtime_role.sql` (role + grants + default privileges; no table change).
- **Backend:**
  - `Application.kt`: main-pool resolution, a `migrate` entry point, and Flyway moved onto migrator credentials.
  - `backend/ktor/build.gradle.kts`: the main class becomes `id.nearyou.app.ApplicationKt`, which delegates to `EngineMain`.
- **Ops:**
  - `.github/workflows/deploy-staging.yml` (migrate job + service secrets);
  - `.github/workflows/ci.yml` (test lane env);
  - `dev/scripts/provision-main-app-staging.sh` (new; also creates the migrate SA);
  - `provision-admin-app-staging.sh` and `promote-staging-user.sh` run their owner-slot jobs as the migrate SA;
  - the Dockerfile comment.
- **Tests:**
  - `MigrationV47SmokeTest`;
  - `MainDataSourceConfigTest`;
  - a deploy-workflow pin;
  - the bootstrap and audit-bypass helper switch to migrator connections;
  - owner-level suites move to the migrator pool.
- **Admin / mobile surfaces:** no route, template, string or wire change (docs/12: backend + ops only).
- **Operator steps:**
  - Run the provisioning script on staging before the branch deploy (O1).
  - After the merge deploy is serving, revoke the compute SA's `secretAccessor` on `staging-db-password` (docs/10).
  - The compute SA's project `roles/editor` stays; a least-privilege runtime SA is #710.
  - A production `main_app` login, the `main-app-db-connection-string` slot, and a production migrate job are deferred to Bucket 2 (Open Decision #36). Production refuses to boot without the slot.

Closes #657.
