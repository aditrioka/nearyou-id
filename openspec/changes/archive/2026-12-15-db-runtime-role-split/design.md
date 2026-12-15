## Context

`Application.module()` builds one Hikari pool from `db.url` / `db.user` / `db.password` (`DB_URL` / `DB_USER` / `DB_PASSWORD`). When `RUN_FLYWAY_ON_STARTUP=true` it runs Flyway on that same pool before serving. On staging that role is `postgres`. Since #546 the admin module has its own `admin_app` pool; the rest of the API, including the CSAM service and the data-export worker that `admin(...)` receives, runs as the owner.

Read-only checks on staging (2026-12-14):

- PG 17.6. `postgres` is not a superuser: it has CREATEROLE and BYPASSRLS, `pg_read_all_data`, and membership in `supabase_privileged_role`. It owns all 36 app tables, the 2 views, the 4 trigger functions, schema `private` and V45's `SECURITY DEFINER` function. No `main_app` or `flyway_migrator` role exists.
- `staging-db-url` points at the direct host on `:5432` with `sslmode=require`, and `staging-db-user` is `postgres`. There is no pooler, so a `main_app` URI has the same shape as `admin_app`'s.
- `supautils`:
  - `policy_grants` and `drop_trigger_grants` on `realtime.messages` name `postgres` only;
  - `privileged_role_allowed_configs` includes `session_replication_role`.
- Schema `public`: PUBLIC holds USAGE only. A new role cannot create objects there.
- `postgres` has `search_path = "$user", public, extensions`. A new role gets `"$user", public`. App SQL uses nothing in `extensions`: hashing is done in Kotlin, and PostGIS / `pg_trgm` / `btree_gist` live in `public`.
- `postgres` holds ADMIN on the roles it creates but not SET (`createrole_self_grant = ''`).
- The deployer SA has `run.admin` and `iam.serviceAccountUser`. The runtime SA is the default compute SA: it holds `secretAccessor` on `staging-db-*` and project-level `roles/editor`.
- RLS is off on every app table. This change does not touch RLS, so the "JWT `sub` not in `public.users` → deny" rule does not apply.

## Goals / Non-Goals

**Goals**
- The serving process connects as a role that owns nothing, holds no DDL, is not a Supabase privileged role, and cannot weaken the V43 guard.
- The owner credentials are not present in the serving container, and its runtime SA cannot read them from Secret Manager.
- A migration that adds a table cannot leave the runtime without grants.
- CI proves the API code runs on the runtime role's privileges.

**Non-Goals**
- A dedicated `flyway_migrator` owner role on Supabase (D1).
- Least-privilege trimming per table for `main_app`. It gets DML on every app table, which matches docs/04 "row-level access to operational tables".
- Production provisioning and a production deploy workflow (Bucket 2; declared as a requirement).
- The `admin_app` role and grants. They are unchanged, including the SELECT on `refresh_tokens` that the dashboard relies on.

## Decisions

**D1: the migrator stays `postgres` on Supabase.** `flyway_migrator` names the role that runs migrations, bound to the `staging-db-*` / `db-*` slots. On Supabase that role is `postgres`.

- A separate owner would need about 45 live objects re-owned, including the V45 `SECURITY DEFINER` function, whose behaviour depends on its owner. V44's default privileges would also have to be re-applied for it.
- It would lose the realtime-policy grants `supautils` gives only to `postgres`, so the next realtime-policy migration would fail.
- The DDL capability is inherent to whichever role migrates. The exposure #657 describes comes from the serving process holding that role, which D2 and D3 remove.

*Alternative:* `REASSIGN` to a new `flyway_migrator`. Rejected for the reasons above (operator decision 2026-12-14).

**D2: grants live in Flyway (V47), the password does not.**

- `admin_app` keeps its grants in a hand-applied file because the admin module touches a fixed, small set of tables.
- The main API touches almost every new table. A hand-applied file would make the runtime fail on every deploy that adds a table until someone re-ran the script. So V47 grants on what exists and sets the migrating role's default privileges for what comes next.
- The role must exist for the grants to land, so V47 creates it NOLOGIN when it is absent: cluster-wide, idempotent, its `CREATE ROLE` guarded by an exception handler for `duplicate_object` / `unique_violation` (two concurrent first runs). That also works on the plain-Postgres test lane, which removes #546's reason for keeping grants out of Flyway.
- LOGIN and the password stay operational: the provisioning script sets them from Secret Manager.

The grant loops follow V44's shape: only objects `current_user` owns, extension members skipped. On Supabase this leaves out the PostGIS objects that `supabase_admin` owns; locally it leaves out `spatial_ref_sys`. Specifics:

- **Tables** (`r`, `p`): SELECT, INSERT, UPDATE, DELETE.
- **Views and matviews:** SELECT.
- **Sequences:** USAGE, SELECT. None exist today; this keeps serial columns working.
- **Routines in `public`:** EXECUTE. After V44, PUBLIC has none. Trigger functions do not need it; future non-trigger helpers will.
- **`admin_actions_log`:** SELECT, INSERT, then `REVOKE UPDATE, DELETE, TRUNCATE`. The main pool writes audit rows for CSAM, data export and orphan cleanup.
- **`flyway_schema_history`:** no privilege.
- **Defaults:** `ALTER DEFAULT PRIVILEGES IN SCHEMA public` grants the same to `main_app` for future tables, sequences and functions, with no `FOR ROLE`. Like V44, it targets the role running Flyway.

V47 does not try `ALTER ROLE … NOSUPERUSER` and similar: on Supabase only a superuser may touch the SUPERUSER attribute. The defaults of `CREATE ROLE` already give none of those attributes, and the smoke test asserts them.

**D3: the main pool requires the slot outside local dev/test.** `resolveMainDbConfig` mirrors `resolveAdminDataSource`:

- the value comes from `SecretResolver.resolve("main-app-db-connection-string")` and is parsed by `DbConfig.fromPostgresUri`;
- if the slot is unset, boot fails unless the env is `test`/`dev`/`development`, which fall back to `db.*` with a WARN.

It returns a `DbConfig` rather than a `DataSource` because `DbDispatchers` needs the pool size. A silent fallback in staging would reopen the hole.

On Cloud Run the failure is contained:

- a missing slot fails `gcloud run deploy` before a revision exists;
- a wrong password boots the app, but `/health/ready` returns 503 (Hikari `initializationFailTimeout=-1`), the startup probe rejects the revision, and the old revision keeps serving.

**D4: migrations run as a pre-deploy Cloud Run Job.**

- The Gradle `application` main class becomes `id.nearyou.app.ApplicationKt`. Its `main` runs `runMigrations(...)` and returns for `migrate`, and calls `EngineMain.main(args)` otherwise, so `bin/ktor` and the Dockerfile entrypoint are unchanged.
- The migrate path reads `db.*` through the same `application.conf` `${?ENV}` bindings (HOCON load, no `System.getenv` of a secret). Flyway gets its own driver-managed connections, not the Hikari pool: no 30 s socket timeout on a long migration, and nothing left open.
- `deploy-staging.yml`:
  - runs `gcloud run jobs deploy nearyou-migrate-staging --image=$IMAGE --args=migrate` with only the three `staging-db-*` secrets, as the `nearyou-migrate-staging` SA (D8);
  - then `gcloud run jobs execute --wait`;
  - then deploys the service with `MAIN_APP_DB_CONNECTION_STRING` and without `DB_*` / `RUN_FLYWAY_ON_STARTUP`.
- A failed execution stops the workflow before the service changes. V47 is additive, so the old revision keeps working against a migrated database.
- The concurrency group `deploy-staging` already serialises runs, so two migrations never race. `--max-instances=1` stays (a cost cap now, not a Flyway lock).
- The local `RUN_FLYWAY_ON_STARTUP=true` switch (verify-loop) stays and calls the same `runMigrations` with the migrator config.

*Alternative:* keep startup Flyway on a separate owner connection. It is smaller, but the owner password would stay in the serving env. Rejected (operator decision).

**D5: the test lane runs as `main_app`.** Every DB suite builds its pool from `DB_USER` / `DB_PASSWORD`. CI sets `DB_USER=main_app` and adds `DB_MIGRATOR_USER=postgres`.

- `KotestProjectConfig` probes and migrates as the migrator. On a localhost database it then runs `ALTER ROLE main_app WITH LOGIN PASSWORD <DB_PASSWORD>`, the same convention and localhost guard as `AdminAppRole`.
- `TestDb` (test sources) exposes the migrator credentials. Suites whose subject is the schema or the owner use it: migration smoke tests, realtime RLS run as `authenticated`, `AdminAppRole` provisioning, and DDL/EXPLAIN tests.
- `withAuditLogImmutabilityBypassed` opens its own migrator connection, because `main_app` can neither `SET session_replication_role` nor DELETE from the log.
- Everything else, including every main-pool repository, service and worker under test, connects as `main_app` in CI.
- Local runs default to `DB_USER=postgres`, as before. docs/13 § 5 gains the `main_app` variant.

**D6: provisioning is a single operator command.** `provision-main-app-staging.sh` is idempotent:

- it creates `staging-main-app-db-password` from `openssl rand -hex 32` if the slot is absent (hex is URI-safe);
- it adds a `staging-main-app-db-connection-string` version composed in a pipe from the `staging-db-url` host and the password slot. The value never enters a shell variable, argv or disk;
- it creates the `nearyou-migrate-staging` SA when absent and grants it `secretAccessor` on the three `staging-db-*` slots and the `main_app` password slot (D8);
- it grants the runtime SA `secretAccessor` on the connection-string slot only;
- it runs a one-shot `postgres:16-alpine` job, as the migrate SA and the owner role, that does `CREATE` or `ALTER ROLE main_app LOGIN PASSWORD`. A failure re-raises with its SQLSTATE only, and psql runs with `SHOW_CONTEXT=never`, so the password is never echoed.

The order of V47 and the script does not matter: both create the role only when it is absent.

**D7: staging smoke without handling the password.** `postgres` cannot `SET ROLE main_app` (no SET option). The smoke grants itself SET inside the transaction, runs the checks as `main_app`, and rolls everything back:

```sql
BEGIN;
GRANT main_app TO postgres WITH SET TRUE, INHERIT FALSE;
SET LOCAL ROLE main_app;
-- checks
ROLLBACK;
```

Separately, the live service shows up in `pg_stat_activity` as `usename = main_app`.

**D8: the owner slots belong to a dedicated migrate SA.** Not binding `DB_PASSWORD` is not enough: the service and the old migrate path ran as the default compute SA, which has `secretAccessor` on `staging-db-password`. Code in the container could fetch it with the metadata token.

- The migrate job runs with `--service-account=nearyou-migrate-staging@…`. So do the owner-slot dev jobs (`provision-main-app-staging.sh`, `provision-admin-app-staging.sh`, `promote-staging-user.sh`). The deployer's project-level `iam.serviceAccountUser` covers acting as it.
- After the merge deploy, an operator step revokes the compute SA's `secretAccessor` on `staging-db-password` (docs/10). It must come after: until then the serving revision binds `DB_PASSWORD`, and a cold start would fail to resolve it.
- `staging-db-url` and `staging-db-user` stay readable by the compute SA: neither is a credential.

*Residual:* the compute SA keeps project `roles/editor`, which includes acting as other SAs and creating jobs. A container could still launch a job as the migrate SA. Closing that means a least-privilege runtime SA for every staging secret and the scheduler/OIDC wiring, which is a separate change: #710. Operator decision: option A, 2026-12-14.

## Risks / Trade-offs

- **A missing grant shows as a 500 on staging.** Mitigation: the CI lane runs as `main_app`, and the V47 smoke test asserts every owned table is covered.
- **The migrate job's cold start adds about a minute to each deploy.** Accepted.
- **Default privileges are per creating role.** If anything other than the migrator ever creates app objects, it needs the same statements. This is the same limit as V44's, and docs/05 states it.
- **The compute SA's `roles/editor` leaves an indirect path to the owner password** (D8 residual, #710).
- **After the revoke, a revision from before #657 cannot start instances.** It binds `DB_PASSWORD`, which its SA can no longer read. Rollback past #657 re-grants first (below).
- **The branch deploy persists V47 and the role on staging.** Main deploys before merge ignore V47 as a future migration, and the startup-Flyway path on main still runs as `postgres`. V47 is idempotent, so the merge deploy re-checks cleanly.

## Migration Plan

1. O1: the operator runs `provision-main-app-staging.sh`, which also creates the migrate SA and its grants.
2. Branch deploy: the migrate job applies V47, then the service starts as `main_app`.
3. Smoke (D7), `pg_stat_activity`, then `supabase-api-roles-check` → `ok = t`.
4. Merge. The merge deploy runs the migrate job as the migrate SA, then the service.
5. Operator: revoke the compute SA's `secretAccessor` on `staging-db-password` (docs/10), only after step 4's deploy is serving.

**Rollback:**
- redeploy the previous main SHA (its workflow binds `DB_*` and startup Flyway), or `gcloud run services update-traffic --to-revisions=<prev>=100`. After step 5, first re-grant the compute SA `secretAccessor` on `staging-db-password`;
- leave V47 in place: it is additive and inert when unused; never repair Flyway history;
- optional approved cleanup: revoke the grants and `DROP ROLE main_app`.
