## Context

The admin module (`backend/ktor/.../admin`) is mounted in-process by `Application.module()` through `admin(dataSource = …)`. Every admin repository, rate limiter and the audit logger is built from that one `DataSource`. Until this change it was the main API pool, whose role (`postgres` on staging Supabase) owns every table.

The intended separation is already designed and half-provisioned (docs/07 § Data Access Pattern, docs/08 Pre-Phase 1 #28):

- a scoped `admin_app` role, LOGIN, no BYPASSRLS, no DDL;
- per-table grants, with `REVOKE UPDATE, DELETE ON admin_actions_log`;
- a connection string in Secret Manager (`staging-admin-app-db-connection-string`, since 2026-05-17).

Read-only checks on staging (2026-12-11):

- The role exists and the REVOKE holds.
- The role has **no privileges** on 13 tables added after its 2026-05-17 provisioning, 8 of which the admin module uses.
- RLS is off on every public table.
- `postgres` is refused `set_config('session_replication_role', …)` (42501). The staging smoke later showed the plain `SET session_replication_role` statement *is* allowed: Supabase's `supautils` lists it in the privileged role's allowed configs (see D2).
- The slot holds `postgresql://admin_app:***@db.<ref>.supabase.co:5432/postgres?sslmode=require`, the same direct host as the main `DB_URL`.

## Goals / Non-Goals

**Goals**
- The audit log cannot be updated, deleted or truncated by any role through DML. The only escape left is the table owner's DDL (`DISABLE TRIGGER`), which application code never issues (source-scanned) and `admin_app` cannot run.
- The admin module runs as `admin_app` in staging and production, so role grants bind it.
- The grants the admin module needs are tested, not guessed.

**Non-Goals**
- Least-privilege trimming of the existing V1–V22 grants (CRUD stays as provisioned in 2026-05-17). Trimming is a separate audit; the test harness now makes it safe to do later.
- A separate Cloud Run service for admin (docs/07 § Stack) and IAP. Unchanged.
- RLS on admin tables (still out of scope per `admin-schema`). RLS is not touched, so the "JWT `sub` not in `public.users` → deny" test does not apply.
- Production provisioning (Bucket 2, docs/08 Open Decision #36).

## Decisions

**D1 — A trigger, not only the role REVOKE.** A REVOKE binds only connections made as `admin_app`. The main API role owns the table, so a REVOKE cannot bind it, and a Flyway `REVOKE … FROM admin_app` would fail on the test Postgres, where the role does not exist (`admin-schema` keeps grants out of Flyway). A `BEFORE UPDATE OR DELETE` row trigger plus a `BEFORE TRUNCATE` statement trigger is portable and binds every role. It follows the shape of V3's `reserved_usernames_protect_seed`. The row-level form means a zero-row `DELETE` is a no-op rather than an error, which matches "nothing was mutated". The default SQLSTATE `P0001` and the message `admin_actions_log is append-only: <op> rejected` identify the guard.

*Alternative considered:* a statement-level trigger for UPDATE/DELETE. It would reject even zero-row statements, which buys nothing and breaks idempotent cleanup predicates. Rejected.

**D2 — Break-glass is the owner's `DISABLE TRIGGER`.** A future approved purge (retention is "1 year minimum") runs `ALTER TABLE admin_actions_log DISABLE TRIGGER admin_actions_log_immutable` as the table owner in a reviewed one-off. That is DDL `admin_app` cannot run. No GUC-based bypass is offered: any role can set a custom GUC, which would hand `admin_app` the key. Test cleanup uses `session_replication_role = replica`. That is superuser-only on plain Postgres and session-scoped, so parallel specs never see the trigger off. On Supabase, `supautils` also lets the privileged `postgres` role `SET` it, so there the table owner holds two bypasses (this and the DDL), both closed by moving the runtime off `postgres` (#657); `admin_app` holds neither. The helper restores `DEFAULT` in `finally` so a pooled connection never leaks the bypass.

**D3 — The admin pool is required where it matters.** The pool is resolved through `SecretResolver.resolve("admin-app-db-connection-string")`, the secrets convention: the deploy binds the env var.

- **Staging/production:** a missing value fails boot with `check` (outside the local `test`/`dev`/`development` envs, so an unset or mistyped env fails too), the same shape as `resolveInternalOidcAllowedPrincipals`. A silent fallback would quietly reopen the hole this change closes (unlike the fail-soft vendor slots, #356).
- **dev/test:** fall back to the main pool with a WARN, so local runs and `KTOR_ENV=test` need no extra secret.
- **Size 3:** a handful of operators, each route one short transaction. It adds to the main pool (10) against the Supabase connection budget (docs/11 §3.2), well inside the Free direct-connection limit.

**D4 — Parse the libpq URI rather than add three slots.** The canonical slot name in docs/04/05/08/10 is the single `admin-app-db-connection-string`, and it already holds a libpq URI (psql-compatible, used by the provisioning script's verify step). `DbConfig.fromPostgresUri` maps it to a JDBC URL plus separate user and password using `java.net.URI`. Its error messages never echo the input, and `DbConfig.toString` no longer prints the password. *Alternative:* bind the three companion slots (`-db-url/-user/-password`) via `application.conf`. That doubles the production slot count for no gain. Rejected.

**D5 — Shared collaborators stay on the main pool.** `admin(...)` receives instances built in `Application.module()`: the CSAM repository and takedown service, and the data-export worker (it also receives the RevenueCat granter, which holds no data source). They keep their main-pool connections, exactly as the webhook and the workers use them. The admin pool covers what the admin module builds itself. The test harness mirrors this: it builds the CSAM collaborators on the superuser pool and mounts `admin(...)` on the `admin_app` pool.

**D6 — One grants file, proven by the admin suite.** `dev/scripts/admin-app-grants.sql` is the single source. The provisioning script splices it into its Cloud Run Job SQL. The test harness (`AdminAppRole`) creates the role on the test database and applies the same file once per JVM. Because `withAdminApp` defaults to that pool, all ~60 admin route suites exercise the real grant set. A missing grant surfaces as a 500 or `42501` in CI, not on staging.

The file adds grants for the 8 tables the admin module touches after V22. Grants follow the admin code's use:

- **SELECT only:** `post_edits`, `subscription_events`, `granted_entitlements`.
- **SELECT + UPDATE:** `appeals`, `deletion_requests`, `data_export_requests`.
- **Column-level only:** `csam_detection_archive`: SELECT (`id`, `kominfo_reported_at`) + UPDATE (`kominfo_report_id`, `kominfo_reported_at`), the Kominfo stamp. Every other CSAM read runs on the main-pool `CsamRepository` (D5), so `admin_app` cannot read or rewrite the hash or the encrypted metadata.
- **SELECT + INSERT + UPDATE:** `username_flag_overrides`.

It grants nothing on `deletion_log`, `image_uploads`, `login_events` or `referral_tickets`; the admin module does not touch them. The REVOKE gains `TRUNCATE` (belt-and-braces; no grant ever gave it).

## Risks / Trade-offs

- **Staging grants lag the code.** If the branch deploys before the grants are applied, admin pages on the 8 new tables return 500 (other pages work). *Mitigation:* the grants are applied before the branch deploy (preflight H1), and the smoke GETs every admin list page.
- **Slot/role password drift.** If the connection-string slot's password differs from the role's, admin login fails (the main API is unaffected; `/health/ready` probes only the main pool). *Mitigation:* the smoke catches it; the fix is re-running the provisioning script, which re-syncs the role password from `staging-admin-app-db-password`.
- **Permanent on staging.** A branch deploy of V43 leaves the trigger in the shared staging DB even if `main` redeploys (Flyway ignores the future migration; DDL is not rolled back). That is the intended end state. Other sessions' smoke cleanups must stop deleting audit rows (relayed via the orchestrator).
- **`pg_database_size` under `admin_app`.** The dashboard widget already degrades when the size query is unavailable (`admin-operational-dashboard`). On Supabase, `admin_app` has `CONNECT` via `PUBLIC`, so it is expected to keep working; the smoke checks it.

## Migration Plan

1. Apply `dev/scripts/admin-app-grants.sql` to staging `admin_app` (additive; harmless for the running `main` revision).
2. Branch-deploy: Flyway applies V43, and the admin pool connects as `admin_app`.
3. Smoke:
   - every admin list page renders;
   - a login, and one state-changing admin action, write audit rows;
   - `UPDATE` and `DELETE` on a smoke audit row are rejected, as `postgres` (trigger, P0001) and as `admin_app` (grant, 42501).
4. Merge; the `main` deploy sees V43's checksum unchanged and the same slot mapping.

Rollback: redeploy the previous revision. The admin pool goes away with it; the trigger stays, which is safe, because no shipped code updates or deletes audit rows.
