## 0. Preflight

- [x] 0.1 Confirm V47 is the next free Flyway version against `origin/main` and every open PR. V47 is reserved by the orchestrator, and V46 (#703) is merged.
- [x] 0.2 Read-only check of staging state, using the Supabase MCP and `gcloud` with values redacted:
  - roles and attributes; object ownership; supautils settings; the `public` schema ACL; extension schemas;
  - the DB slot shape (direct host, `:5432`) and the existing slot names;
  - deployer and runtime SA IAM.
- [x] 0.3 Send the operator decisions (D1–D5) and steps (O1–O3) to the orchestrator before writing code (shared notes `STG-51-657-preflight.md`). All recommended options were accepted on 2026-12-14.

## 1. Schema (V47)

- [x] 1.1 Add `V47__main_app_runtime_role.sql`:
  - create the role (NOLOGIN, if absent);
  - grant on owned relations and routines, using a V44-style loop that skips extension members;
  - set the exceptions for `admin_actions_log` and `flyway_schema_history`;
  - set the default privileges in `public`;
  - keep it idempotent.
- [x] 1.2 Add `MigrationV47SmokeTest`. It covers:
  - the role's attributes and memberships;
  - DML on `posts`, and the catalog check that every owned table is covered;
  - on the log: INSERT and SELECT succeed, while UPDATE, DELETE and TRUNCATE fail with 42501;
  - `flyway_schema_history` → 42501;
  - a table created later by the migrator gets the grant automatically (rolled-back transaction);
  - DDL, DISABLE/DROP TRIGGER, CREATE OR REPLACE FUNCTION and `SET session_replication_role` → 42501;
  - re-applying the migration keeps LOGIN and the grants.

## 2. Runtime pool + migrate entry point

- [x] 2.1 `Application.kt`:
  - `resolveMainDbConfig`: the slot is required outside local envs, with a WARN fallback to `db.*`;
  - the main pool is built from it;
  - `runMigrations(DbConfig)`: validate first; repair-and-retry only when the validation errors are a FAILED migration plus at most pending ones, else fail (no blind repair of drift, also next to a FAILED row); on Flyway's own connections;
  - `RUN_FLYWAY_ON_STARTUP` uses the migrator config;
  - `main`: `migrate` runs `runMigrations` on the HOCON `db.*` and returns; anything else calls `EngineMain`.
- [x] 2.2 `backend/ktor/build.gradle.kts`: the main class becomes `id.nearyou.app.ApplicationKt`. Update the Dockerfile comment.
- [x] 2.3 Add `MainDataSourceConfigTest`: slot set, slot missing in staging / production / unset / typo env (boot fails, names the slot), and the local fallback.

## 3. Deploy + provisioning

- [x] 3.1 `deploy-staging.yml`:
  - a migrate job step (`gcloud run jobs deploy … --args=migrate` with the `staging-db-*` secrets, then `execute --wait`, a pointer to the job's logs on failure) before the service deploy;
  - the service binds `MAIN_APP_DB_CONNECTION_STRING` and drops `DB_*` / `RUN_FLYWAY_ON_STARTUP`;
  - update the `max-instances` comment.
- [x] 3.2 Add a deploy-workflow pin test for the order and the secret sets.
- [x] 3.3 Add `dev/scripts/provision-main-app-staging.sh` (D6).
- [x] 3.4 Operator: run the provisioning script on staging (O1), then run it a second time to confirm it converges. The orchestrator relays the command.
  - Done 2026-12-15. The first run stopped at the job step: the operator's gcloud ran on Python 3.9 (fixed with `CLOUDSDK_PYTHON` set to Python 3.12). The second run converged the first three steps (password kept, connection string re-added as version 2, the SA and its bindings already present) and created `main_app` LOGIN. The ALTER path for an existing role was not re-run on staging.
- [x] 3.5 Dedicated migrate SA (D8, operator decision option A): the migrate job and the owner-slot dev scripts run as `nearyou-migrate-staging`; the provisioning script creates it and its grants; the runtime SA gets the connection-string slot only. The workflow pin test asserts the job's `--service-account`. `roles/editor` residual filed as #710.
- [ ] 3.6 Operator, after the merge deploy is serving: revoke the compute SA's `secretAccessor` on `staging-db-password` (docs/10). The orchestrator relays the command. Then read `gcloud secrets get-iam-policy staging-db-password`: the migrate SA is listed and the compute SA is not.

## 4. Test lane as main_app

- [x] 4.1 Add `TestDb` (migrator credentials). `KotestProjectConfig` migrates as the migrator and gives the local `main_app` LOGIN.
- [x] 4.2 `withAuditLogImmutabilityBypassed` opens its own migrator connection. Update every call site.
- [x] 4.3 Move owner-subject suites to migrator connections: migration smoke tests, realtime RLS, `AdminAppRole` provisioning, and DDL/EXPLAIN checks.
- [x] 4.4 `ci.yml` test job: `DB_USER=main_app`, `DB_MIGRATOR_USER=postgres`.
- [x] 4.5 Run the backend suites as `main_app` on a throwaway Postgres and fix every failure. Fix a missing privilege in V47, never by moving an app-code suite to the migrator.
  - Slot D, 3243 tests: 3 failures, all in this change's own tests (two V47 smoke query bugs, one comment that the V43 source scan flagged). No app suite needed the owner or a V47 grant.
- [x] 4.6 Security-lens hardening:
  - the migrate step prints no job log lines into the public Actions log;
  - the provisioning script reads the password slot before it composes the connection string, and re-raises a failed CREATE/ALTER ROLE with its SQLSTATE only;
  - `RUN_FLYWAY_ON_STARTUP` fails boot outside local envs;
  - outside local envs a main-app slot for any user but `main_app` fails boot;
  - V47 refuses an existing `main_app` that is elevated or a member of any role, and the smoke checks there is no CREATE on any schema or the database;
  - docs/05: `SECURITY DEFINER` functions go in `private`.

- [x] 4.7 General-lens hardening:
  - `runMigrations` repairs only a FAILED migration and fails on checksum drift; `RunMigrationsTest` covers a no-op re-run, a failed connection, drift (no repair, also next to a FAILED row), FAILED alone and FAILED plus pending (repair + retry) in a scratch database with probe migrations;
  - the V47 smoke checks each privilege on its own (a privilege list is any-of) and that a re-apply keeps the password;
  - the main-app user check accepts the Supavisor pooler form `main_app.<project-ref>`;
  - stale "Flyway at startup" lines in docs/04, docs/07, docs/08, docs/10 and the migration-pipeline Purpose.
- [x] 4.8 OpenSpec- and test-coverage-lens hardening:
  - `runMigrations` repairs only when every validation error is a FAILED or a pending migration, so drift next to a FAILED row fails unrepaired;
  - `RunMigrationsTest` covers the `migrate` dispatch of `main()` (returns without serving; throws on a bad role), a migration whose SQL fails, and the logged `action=abort` / `action=repair_failed_and_retry`;
  - `dev/scripts/main-app-role-check.sql`, a one-row `ok` check of `main_app`'s posture, runs in the Supabase-parity lane, in `MigrationV47SmokeTest` and in the staging smoke; ten kinds of breakage each flip it to `f`;
  - pins: the CI test lane's `DB_USER: main_app`, the anchored main-pool wiring, any form of an owner binding on the service, and near-miss role names refused;
  - the production deferral names its blocker and tracking issue (#554); the owner-password claim states the `roles/editor` residue (#710).

## 5. Docs

- [x] 5.1 docs/04:
  - § Database Role Separation: the shipped mapping; the migrator is `postgres` on Supabase;
  - the `encrypted_metadata` line, to match docs/07;
  - the stack-table row for Flyway;
  - the cold-start caveat.
- [x] 5.2 docs/05 § Supabase API roles: limits and default privileges with V47.
- [x] 5.3 docs/07 § Data Access Pattern: the runtime is `main_app`, and the DDL and replica bypasses are owner-only.
- [x] 5.4 docs/10: the staging slots for `main_app`, and the prod slot list. docs/13: the test lane env, the local recipe, and the deploy row.
- [x] 5.5 `openspec/project.md` § Coding Conventions: the role mapping. Update the verify-loop skill line about `RUN_FLYWAY_ON_STARTUP` if its wording no longer holds.

## 6. Verification

- [x] 6.1 Local E2E, slot D (Ktor 8184, PG 54334, Redis 63794). Build Indonesian SEBELUM/SESUDAH panels:
  - main: the runtime connects as the owner, so the bypasses succeed;
  - branch: `migrate`, then serve as `main_app`; DML works, and DDL, DISABLE TRIGGER, replica mode and UPDATE on the log fail with 42501.
- [x] 6.2 Run the full gate on fresh containers after the orchestrator's "go":
  - command: `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test -Dkotest.tags='!network'`;
  - environment: `DB_USER=main_app`, `DB_MIGRATOR_USER=postgres`.
  - Done 2026-12-15 on fresh slot D. Main: Flyway in the server process, all 10 pool sessions `postgres`, every bypass passes. Branch: `migrate` applies V47 and exits 0 with no port (exit 1 on bad credentials); the service boots with no `DB_*`, all 10 sessions `main_app`, every bypass refused; on `KTOR_ENV=staging` boot fails without the slot, with a `postgres` slot, and with `RUN_FLYWAY_ON_STARTUP`. Evidence stays outside the repo.
  - Gate: 3253 tests, 0 failed (1 CI-only test skipped), as `main_app`; ktlint, detekt and detekt-rules tests green.
- [x] 6.3 Four-lens review (general, security-and-invariant, OpenSpec, test-coverage), one sub-agent at a time.
- [x] 6.4 Staging, using the orchestrator's slot and with approval:
  - the branch deploy runs the migrate job (V47 applied), then the service starts as `main_app`;
  - check `pg_stat_activity`;
  - run the rolled-back D7 smoke (`SET LOCAL ROLE main_app`; supautils may judge `session_user`, so a refusal that passes here is also confirmed by the live `main_app` sessions);
  - run `dev/scripts/main-app-role-check.sql` read-only → `ok = t`; it covers Supabase's extra schemas (`extensions`, `graphql`, `storage`, `realtime`, …) for CREATE, and memberships and attributes;
  - run `supabase-api-roles-check` → `ok = t`;
  - smoke the API and admin.
  - Done 2026-12-15, deploy run 49450445099. V47 applied by the migrate job (rank 46, success). The service has no `DB_*`; 10 pool sessions are `main_app`, none `postgres`. `/health/ready` 200 with postgres, redis and realtime ok; `/admin/` redirects to the login page. D7, rolled back: DML on `posts` and SELECT on the audit log work; the replica bypass, DISABLE TRIGGER, CREATE in `public` and reading the Flyway history fail with 42501. supautils refused the replica bypass even though `session_user` was `postgres`. `SET ROLE` is judged on `session_user`, so D7 checks that `main_app` is a member of no role instead of trying it. `main-app-role-check.sql` and `supabase-api-roles-check.sql` both return `ok = t`. Authenticated API calls were not exercised: they need a session write, which is outside the smoke.
- [x] 6.5 Archive. Fill the new `database-role-separation` spec's Purpose from the proposal (the CLI writes "TBD - created by archiving"). Confirm CI is green, including `migrate-supabase-parity`. Report "ready <sha>".
