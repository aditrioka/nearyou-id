## 0. Preflight

- [x] 0.1 Confirm #534 is still open, unclaimed and not built, and check staging read-only (PG version, size, extensions, roles, RLS, existing jobs, slots, schedulers, service accounts).
- [x] 0.2 Send the operator steps (R2 bucket, lifecycle and lock rules, tokens; provisioning script; drill) and the decisions (schedule, staging RPO, dropping layer 3, migration number) to the orchestrator.
- [x] 0.3 **Human-required:** operator creates the bucket, its rules and the two tokens in the Cloudflare dashboard (runbook § One-time setup).
- [x] 0.4 **Human-required:** operator runs `dev/scripts/provision-backup-staging.sh`, then `--drill`.

## 1. Backup and restore image (`dev/backup/`)

- [x] 1.1 `Dockerfile`, `backup.sh`, `restore-reconcile.sh`, `reconcile.sql`, `backup-role.sql`.
- [x] 1.2 `local-drill.sh`: the full cycle against throwaway containers (PG 17, MinIO, throwaway age key), with these guards: `backup_app` cannot write, a failed dump uploads nothing, ciphertext only, non-empty target, stale backup, foreign key, truncated object, object dated in the future, restore without superuser, request cancelled after the dump, incomplete off-site log.
- [x] 1.3 Run it in `ci.yml` (`migrate-supabase-parity` job).

## 2. Worker

- [x] 2.1 `AccountHardDeleteWorker` publishes the last 30 days of `deletion_log` after its commits, on both paths; wire the bound `ObjectStore` in `Application.kt`.
- [x] 2.2 `DeletionLogPublishTest`: object key and contents, failed copy repaired by the next run, hanging store, unconfigured store, immediate path, 30-day window.
- [x] 2.3 `BackupReconcileParityTest`: same tables and columns in both sources; same resulting state for two identical accounts.

## 3. Schema

- [x] 3.1 `V50__deletion_log_append_only.sql`: revoke UPDATE, DELETE and TRUNCATE on `deletion_log` from `main_app`. Extend `dev/scripts/main-app-role-check.sql` and add a smoke test. Move test cleanups that delete from `deletion_log` to the migrator connection.

## 4. Staging provisioning

- [x] 4.1 `dev/scripts/provision-backup-staging.sh` (idempotent; `--no-schedule`, `--drill`).
- [x] 4.2 Test it against a fake `gcloud`: first run, re-run, failed key generation, slots that cannot be seen. The age key never changes and no secret reaches the output or argv.

## 5. Docs

- [x] 5.1 Runbook `dev/docs/backup-restore.md`: one-time setup, drill, disaster recovery steps, what a restore does not bring back, drill record.
- [x] 5.2 docs/04 § Backup Strategy, docs/05 secrets line, docs/06 retention row, docs/07 schedules, docs/08 items, docs/10 checklist, docs/13 test map, `openspec/project.md`.

## 6. Verification

- [x] 6.1 Local drill passes, log captured.
- [x] 6.2 Gate: `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :backend:ktor:installDist` on fresh containers as `main_app`.
- [x] 6.3 Review: four lenses (secrets, encryption, migration), two at a time.
- [x] 6.4 Staging drill after 0.3 and 0.4; timings recorded in the runbook.
