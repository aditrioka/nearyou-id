## 0. Preflight

- [x] 0.1 Re-verify V43 is the next free Flyway version against `origin/main` and every open PR.
- [x] 0.2 Read-only check of staging state (Supabase MCP + `gcloud`, password redacted):
  - the `admin_app` role, its grants, RLS, triggers;
  - the slot shape and IAM;
  - whether `postgres` can set `session_replication_role`.
- [x] 0.3 Surface operator steps (H1–H5) to the orchestrator before writing code (shared notes `STG-32-546-preflight.md`).

## 1. Schema (V43)

- [x] 1.1 Add `V43__admin_actions_log_immutable.sql`: the reject function, the row-level `BEFORE UPDATE OR DELETE` trigger and the statement-level `BEFORE TRUNCATE` trigger. Idempotent.
- [x] 1.2 `MigrationV43SmokeTest`: V43 applied; both triggers installed and enabled; owner UPDATE/DELETE/TRUNCATE → P0001 with the committed row read back unchanged; a committed re-apply keeps exactly the two enabled triggers and the full guard; `admin_app` UPDATE/DELETE/TRUNCATE/replica → 42501; the cleanup bypass is session-scoped; a source scan proves `src/main/kotlin` never issues `DISABLE TRIGGER` or `session_replication_role`.
- [x] 1.3 Amend `docs/05-Implementation.md` § Admin Actions Log Schema (the immutability line).

## 2. admin_app pool

- [x] 2.1 `DbConfig.fromPostgresUri` (libpq URI → JDBC config) + a password-free `DbConfig.toString`; `DbConfigTest`.
- [x] 2.2 `Application.kt`: build the admin pool from `admin-app-db-connection-string` (size 3, OTel-wrapped). The pool decision is the extracted `resolveAdminDataSource`: fail boot outside the local envs (`test`/`dev`/`development`), WARN fallback inside them; `AdminDataSourceConfigTest` covers both. Mount `admin(...)` on it.
- [x] 2.3 `deploy-staging.yml`: bind `ADMIN_APP_DB_CONNECTION_STRING=staging-admin-app-db-connection-string:latest`.

## 3. Grants

- [x] 3.1 Extract the grants into `dev/scripts/admin-app-grants.sql`. Add the V23–V42 tables the admin module touches, and add `TRUNCATE` to the REVOKE.
- [x] 3.2 `provision-admin-app-staging.sh` splices the file into its job SQL (header updated; psql runs with `SHOW_CONTEXT=never` so a failed `CREATE ROLE … PASSWORD` never echoes the password into the job log).
- [x] 3.4 `csam_detection_archive` is granted column-level only (the Kominfo stamp), after a `REVOKE ALL` so re-runs converge.
- [x] 3.3 Operator/approved: apply the grants to staging `admin_app` before the branch deploy (preflight H1). Applied 2026-12-12 via the Supabase MCP in one transaction; verified: only `csam_detection_archive` (column grants), `deletion_log`, `flyway_schema_history`, `image_uploads`, `login_events`, `referral_tickets` lack SELECT; log INSERT/UPDATE/DELETE/TRUNCATE = t/f/f/f; CSAM metadata read f, Kominfo stamp t.

## 4. Tests run the admin module as admin_app

- [x] 4.1 `AdminAppRole` test support: create the role on the test DB, apply the grants file, and expose one shared pool per JVM.
- [x] 4.2 `withAdminApp` mounts `admin(...)` on `AdminAppRole.dataSource` by default. CSAM collaborators are built on the superuser pool (production mirror). The throwing-DataSource middleware test overrides it; `AdminCsrfMiddlewareTest` (its own echo-route app) also mounts on `AdminAppRole.dataSource`.
- [x] 4.3 Wrap every test cleanup that deletes audit rows in `withAuditLogImmutabilityBypassed` (15 sites).
- [x] 4.4 Run the admin + migration specs on a throwaway Postgres, and fix any grant the suites prove missing (87 specs / 1214 tests as `admin_app`; no grant missing).
- [x] 4.5 Pin the wiring: `AdminAppRole.connectionsServed` proves `withAdminApp` defaults to the admin_app pool (viewer test 7.9, which now also asserts 200); a source pin checks the `Application.kt` slot + `admin(dataSource = adminDataSource)`; hide resolutions on a post and a reply queue row exercise the `posts` / `post_replies` UPDATE grants. The harness pool idles to zero, uses the DB superuser's password (parallel JVMs don't reset each other), and refuses a non-localhost `DB_URL`.

## 5. Docs

- [x] 5.1 `docs/07-Operations.md` § Data Access Pattern: replace the 2026-10-03 status note with the enforced state, the trigger and the break-glass.
- [x] 5.2 `docs/04-Architecture.md` § Config Separation: the sketch names the env-bound slot.
- [x] 5.3 `.claude/skills/verify-loop` cleanup line: audit rows can no longer be deleted on a plain connection.
- [x] 5.4 Spec deltas MODIFY the stale role-level-only immutability text in `admin-schema` (two V16 requirements) and `admin-actions-log-viewer`; docs/07 § Admin Actions Log (Reference) line updated.

## 6. Verification

- [x] 6.1 Full local gate on fresh DB containers (`ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` + `:infra:supabase:test`) — green 2026-12-12: backend 241 specs / 2987 tests, detekt-rules 364, infra/supabase 19.
- [x] 6.2 Four-lens review (general / security-and-invariant / OpenSpec / test-coverage), at most 2 sub-agents in flight.
- [x] 6.3 Staging branch deploy + smoke (staging slot from the orchestrator; deploy run 48874050988 on 56624848, V43 applied, both triggers enabled):
  - every admin list page 200, plus one post's edit history (PostGIS on the admin pool);
  - login + logout write `admin_login_success` + `admin_logout` over `admin_app` (the pool holds `admin_app` sessions);
  - UPDATE on the newest audit row rejected as `postgres` (P0001) and as `admin_app` (42501); the DELETE/TRUNCATE probes were declined at the MCP confirmation and not run (grants show `admin_app` has neither; `MigrationV43SmokeTest` covers the owner's DELETE/TRUNCATE → P0001);
  - `SET session_replication_role = replica` refused (42501) as `admin_app`. As `postgres` it is **allowed** (`supautils`), correcting the preflight's `set_config()` probe; recorded in design D2, the admin-schema delta, docs/07 and #657. The V43 header comment repeats the old claim and stays as applied (checksum-locked).
- [x] 6.4 Evidence (SEBELUM/SESUDAH) saved under the session notes folder and sent to the orchestrator (`evidence/stg32-546-admin-audit-immutable/`: local trigger, local admin E2E, staging before/after + raw H1/H3/app-flow captures).
- [x] 6.5 CI lanes `lint`, `test`, `migrate-supabase-parity`, `merge-gate` green on the head SHA (all ran on `56624848` and, after a close/reopen, on `4f7f618a`, run 48876410666); the archive head re-runs them before the "ready" report to the orchestrator.
