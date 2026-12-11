## Why

`admin_actions_log` is the append-only audit trail that docs/07 and the docs/08 Pre-Launch §5 checks rely on. Its immutability is convention-only at runtime (issue #546, architecture review BARU-B3):

- `Application.kt` passes the main API `dataSource` into `admin(...)`, so the admin module runs on the API's role. That role owns the table and can run DDL (`V24:46-47`).
- The `admin_app` role and its `REVOKE UPDATE, DELETE ON admin_actions_log` exist only in `dev/scripts/provision-admin-app-staging.sh`. No running code connects as `admin_app`.
- No migration guards the table (`grep -i 'revoke|trigger'` over `db/migration` → 0).

One bug, or one hijacked admin session, could rewrite or erase the audit trail.

## What Changes

- **Migration V43** (`V43__admin_actions_log_immutable.sql`): a `BEFORE UPDATE OR DELETE … FOR EACH ROW` trigger and a `BEFORE TRUNCATE … FOR EACH STATEMENT` trigger on `admin_actions_log`. Both raise an exception. They are role-agnostic, so they bind the main API role, `admin_app`, and every future role. The migration is idempotent so a staging branch deploy can re-apply it. It follows the `reserved_usernames_protect_seed` (V3) trigger pattern.
- **Dedicated admin pool.** `admin(...)` gets its own Hikari pool (3 connections), connected as `admin_app`. It is built from the `admin-app-db-connection-string` secret (`ADMIN_APP_DB_CONNECTION_STRING`, a libpq URI parsed by the new `DbConfig.fromPostgresUri`). The role's grants, including the REVOKE, now bind the running admin code. The pool is required outside local dev/test (staging, production, an unset or mistyped env): boot fails without it. dev/test fall back to the main pool with a WARN. Shared collaborators passed into `admin(...)` keep the main pool, as before: the CSAM takedown service and the data-export worker.
- **`deploy-staging.yml`** binds `ADMIN_APP_DB_CONNECTION_STRING=staging-admin-app-db-connection-string:latest`. The slot exists and the runtime SA holds `secretAccessor` (checked read-only).
- **Grants single-sourced** in `dev/scripts/admin-app-grants.sql`, which the provisioning script now applies.
  - The file adds the V23–V42 tables the admin module touches: `appeals`, `csam_detection_archive`, `data_export_requests`, `deletion_requests`, `granted_entitlements`, `post_edits`, `subscription_events`, `username_flag_overrides`. Staging's live role had no privileges on them (the old script already listed `username_flag_overrides`, but the live role still lacked it, so the script had not been re-run since that table landed).
  - The REVOKE now also covers `TRUNCATE`.
- **Tests run the admin module as `admin_app`.** The backend test harness creates an `admin_app` role on the test database from the same grants file, and `AdminAuthTestSupport.withAdminApp` mounts `admin(...)` on that role's pool. Every admin route suite therefore fails if the admin code touches a table the grants do not cover.
- **Test cleanups** that delete audit rows go through `withAuditLogImmutabilityBypassed`. The helper sets `session_replication_role = replica`, which is superuser-only and session-scoped.
- **Docs:**
  - `docs/07` § Data Access Pattern: the "convention-only" status note is replaced by the enforced state.
  - `docs/05` § Admin Actions Log Schema: the immutability line names V43, the role layer and break-glass.
  - `docs/04` § Config Separation: the sketch matches the shipped wiring.
  - `docs/08`: risk-register row, Pre-Launch admin role-scope gate and Phase 1 item 16 describe the trigger + grants-file posture.
  - `docs/11` §3.2 (amended): the admin pool is the one sanctioned second Hikari pool; the budget rule becomes `maxInstances × (poolSize + 3)`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-schema`: `admin_actions_log` is append-only for every database role (V43 trigger). The two V16 requirements that described immutability as role-level only, provisioned in Supabase Console, are MODIFIED to point at the trigger and `dev/scripts/admin-app-grants.sql`.
- `admin-panel-scaffold`: the admin module connects as the scoped `admin_app` role on its own pool; every environment except local dev/test requires it.
- `admin-actions-log-viewer`: the read-only requirement's out-of-scope note now names the V43 trigger and the grants file as the immutability owners (wording only).

## Impact

- **Schema:** `V43__admin_actions_log_immutable.sql` (two triggers + one function; no table/column change).
- **Backend:** `Application.kt` (admin pool wiring); `infra/supabase/.../DataSourceFactory.kt` (`DbConfig.fromPostgresUri`, password-free `toString`).
- **Ops:** `dev/scripts/admin-app-grants.sql` (new), `dev/scripts/provision-admin-app-staging.sh` (reads it), `.github/workflows/deploy-staging.yml` (secret mapping).
- **Tests:** `AdminAppRole` harness + `withAdminApp` default; `MigrationV43SmokeTest`; `DbConfigTest`; 15 test-cleanup sites wrapped in the bypass helper.
- **Admin / mobile surfaces:** no route, template, string or wire change. Admin pages behave the same under the scoped role.
- **Operator steps:**
  - Staging grants must be applied before the branch deploy, by re-running the provisioning script or applying the same GRANTs via the Supabase MCP with approval.
  - A production `admin_app` role and `admin-app-db-connection-string` slot must exist before the first production deploy (Bucket 2).
- **Staging behaviour change:** once V43 is applied, no session can `DELETE FROM admin_actions_log` on staging. The sanctioned break-glass is the owner's `ALTER TABLE … DISABLE TRIGGER` in a reviewed one-off. (Supabase's `supautils` also lets `postgres` run `SET session_replication_role`, an owner-level bypass application code never issues; #657 removes both from the runtime role.) Smoke teardowns leave audit rows and deactivate temp admins instead.

Closes #546.
