## Why

docs/04 § Backup Strategy designs an encrypted weekly dump, an off-site deletion log, a monthly restore test and a reconciliation step. None of it exists (#534, architecture review BARU-10). Today that means:

- **No backup we control.** Staging runs on Supabase Free, which has no backups. Production would have Supabase's own 7 daily ones, inside the account a compromise would take with it.
- **A restore would bring deleted people back.** A dump taken before an account was hard-deleted still holds that person's data, and the `deletion_log` table that would say so is lost with the database. docs/08 lists this as a UU PDP breach risk; its mitigation is the part that was never built.
- **An untested backup is a guess.** No restore has ever been run.

## What Changes

- **Backup job** (`dev/backup/`, one container image, Cloud Run Job `nearyou-backup-staging`): `pg_dump | age -r <public key>` to a private R2 bucket every week, with weekly / monthly / yearly copies. It connects as a new login `backup_app` that can read and nothing else, and it cannot decrypt what it wrote.
- **Restore + reconcile** (same image, job `nearyou-backup-verify-staging`): decrypts the newest dump, restores it into a throwaway Postgres inside the container, replays the deletion log and runs smoke checks. This monthly check *is* the drill. The same script restores into a real, empty target for disaster recovery.
- **Off-site deletion log**: after its commits the hard-delete worker writes the last 30 days of `deletion_log` as a new, never-overwritten object under `deletion-log/` in the API's existing R2 bucket. No new runtime secret.
- **`deletion_log` is append-only for the runtime role** (`main_app` loses UPDATE, DELETE and TRUNCATE). The shipped `account-hard-delete-worker` spec already requires this; V47's blanket grant gave it away.
- **Local drill** `dev/backup/local-drill.sh`, also run in CI when `dev/backup/`, a migration or the hard-delete worker changes: migrate → seed → back up → delete an account after the dump → restore → reconcile → check that the person is gone. A migration that adds a schema, extension or role the dump does not know about fails there.
- **Operator script** `dev/scripts/provision-backup-staging.sh` and the runbook `dev/docs/backup-restore.md`.

Differences from the docs/04 design (docs updated here, reasons in design.md):

| docs/04 said | Now |
|---|---|
| R2 object versioning makes the log tamper-evident | R2 has no versioning. A bucket lock rule forbids overwrite and delete instead |
| One appended object per day, `{user_id, deleted_at, reason, cascade_summary}` | S3 cannot append. One new object per run, with the table's own columns |
| Replay entries in `[dump_timestamp, now]` | Replay everything: a repeat is a no-op, and no clock is trusted |
| `postgres:alpine` image, public key baked in | PostGIS image of the server's major version; public key is job configuration |
| Daily schema-only dump (layer 3) | Dropped: the Flyway migrations in git are the schema |

## Capabilities

### New Capabilities

- `database-backup`: the encrypted dump job and its read-only role, retention, separation of keys, restore with deletion reconciliation, the recurring restore check, and production provisioning as an explicit deferral.

### Modified Capabilities

- `account-hard-delete-worker`: the `deletion_log` requirement no longer calls the off-site export a deferred follow-up and names the runtime role its append-only rule binds; a new requirement covers publishing the log off-site.
- `database-role-separation`: V50 narrows V47's grant on `deletion_log` to SELECT and INSERT.

## Impact

- **Backend**: `AccountHardDeleteWorker` gets the already-bound `ObjectStore`. No route, DTO or string changes; admin and mobile are not affected.
- **Schema**: V50, one REVOKE.
- **Infra (staging)**: one R2 bucket, 2 R2 tokens, 6 secret slots, 2 service accounts, 2 Cloud Run Jobs, 2 Scheduler triggers; about US$0.60 a month. The operator creates the bucket and runs the script.
- **Production**: same image and steps at production bootstrap (Bucket 2); nothing is provisioned there now.
- **CI**: the supabase-parity job runs the local drill, on pull requests that change `dev/backup/`, a migration, the hard-delete worker or `ci.yml`.
