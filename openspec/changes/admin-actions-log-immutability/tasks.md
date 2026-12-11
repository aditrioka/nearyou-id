## 0. Preflight

- [x] 0.1 Re-verify V43 is the next free Flyway version against `origin/main` and every open PR.
- [x] 0.2 Read-only check of staging state (Supabase MCP + `gcloud`, password redacted):
  - the `admin_app` role, its grants, RLS, triggers;
  - the slot shape and IAM;
  - whether `postgres` can set `session_replication_role`.
- [x] 0.3 Surface operator steps (H1–H5) to the orchestrator before writing code (shared notes `STG-32-546-preflight.md`).

## 1. Schema (V43)

- [x] 1.1 Add `V43__admin_actions_log_immutable.sql`: the reject function, the row-level `BEFORE UPDATE OR DELETE` trigger and the statement-level `BEFORE TRUNCATE` trigger. Idempotent.
- [x] 1.2 `MigrationV43SmokeTest`: V43 applied; both triggers installed and enabled; owner UPDATE/DELETE/TRUNCATE → P0001; re-apply clean; `admin_app` UPDATE/DELETE/TRUNCATE/replica → 42501; the cleanup bypass is session-scoped.
- [x] 1.3 Amend `docs/05-Implementation.md` § Admin Actions Log Schema (the immutability line).

## 2. admin_app pool

- [x] 2.1 `DbConfig.fromPostgresUri` (libpq URI → JDBC config) + a password-free `DbConfig.toString`; `DbConfigTest`.
- [x] 2.2 `Application.kt`: build the admin pool from `admin-app-db-connection-string` (size 3, OTel-wrapped). `require` in staging/production; WARN fallback elsewhere. Mount `admin(...)` on it.
- [x] 2.3 `deploy-staging.yml`: bind `ADMIN_APP_DB_CONNECTION_STRING=staging-admin-app-db-connection-string:latest`.

## 3. Grants

- [x] 3.1 Extract the grants into `dev/scripts/admin-app-grants.sql`. Add the V23–V42 tables the admin module touches, and add `TRUNCATE` to the REVOKE.
- [x] 3.2 `provision-admin-app-staging.sh` splices the file into its job SQL (header updated).
- [ ] 3.3 Operator/approved: apply the grants to staging `admin_app` before the branch deploy (preflight H1).

## 4. Tests run the admin module as admin_app

- [x] 4.1 `AdminAppRole` test support: create the role on the test DB, apply the grants file, and expose one shared pool per JVM.
- [x] 4.2 `withAdminApp` mounts `admin(...)` on `AdminAppRole.dataSource` by default. CSAM collaborators are built on the superuser pool (production mirror). The throwing-DataSource middleware test overrides it.
- [x] 4.3 Wrap every test cleanup that deletes audit rows in `withAuditLogImmutabilityBypassed` (14 sites).
- [ ] 4.4 Run the admin + migration specs on a throwaway Postgres, and fix any grant the suites prove missing.

## 5. Docs

- [x] 5.1 `docs/07-Operations.md` § Data Access Pattern: replace the 2026-10-03 status note with the enforced state, the trigger and the break-glass.
- [x] 5.2 `docs/04-Architecture.md` § Config Separation: the sketch names the env-bound slot.
- [x] 5.3 `.claude/skills/verify-loop` cleanup line: audit rows can no longer be deleted on a plain connection.

## 6. Verification

- [ ] 6.1 Full local gate on fresh DB containers (`ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` + `:infra:supabase:test`).
- [ ] 6.2 Four-lens review (general / security-and-invariant / OpenSpec / test-coverage), at most 2 sub-agents in flight.
- [ ] 6.3 Staging branch deploy + smoke (staging slot from the orchestrator):
  - every admin list page 200;
  - login + one action writes audit rows over `admin_app`;
  - UPDATE/DELETE on a smoke audit row rejected as `postgres` (P0001) and as `admin_app` (42501).
- [ ] 6.4 Evidence (SEBELUM/SESUDAH) saved under the session notes folder and sent to the orchestrator.
- [ ] 6.5 CI lanes `lint`, `test`, `migrate-supabase-parity`, `merge-gate` green on the head SHA; report "ready" to the orchestrator.
