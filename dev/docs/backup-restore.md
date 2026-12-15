# Database backup and restore

Every week a Cloud Run Job dumps the database, encrypts the dump and stores it in a private R2
bucket. Every month a second job restores the newest dump into a throwaway Postgres inside its own
container and checks it. Design: [`docs/04-Architecture.md` § Backup Strategy](/docs/04-Architecture.md#backup-strategy-cloud-run-jobs).
Spec: `database-backup`. Code: [`dev/backup/`](/dev/backup/).

| Job (staging) | When (WIB) | Can read | Cannot |
|---|---|---|---|
| `nearyou-backup-staging` | Sunday 02:00 | the whole database, as `backup_app` (read-only) | decrypt a backup, write to the database |
| `nearyou-backup-verify-staging` | the 1st, 03:00 | the backups, the private key, the API's R2 bucket (for the deletion log) | reach any live database, write to R2 |

**A dump is as sensitive as the database.** It holds every table: private messages, dates of birth, admin
password hashes (Argon2id) and admin TOTP secrets (stored encrypted; their key is not in the dump).
A restore needs all of it. That is why a dump exists only encrypted, and why the job that can read all
tables has no key to open a dump.

**Deleted accounts.** A dump holds everyone who was live when it was taken, including people whose
account was deleted later. The hard-delete worker therefore copies `deletion_log` to
`deletion-log/` in the API's R2 bucket, outside the database. A restore replays it before it reports
success. Never put a restored database into service without that step.

**What you can lose.** On staging, up to one week of data (the backup interval). In production,
Supabase's own daily backups cover the last 7 days as well.

## One-time setup (operator)

In the Cloudflare dashboard, R2:

1. Create the bucket `nearyou-backups-staging`. Location Asia Pacific, Standard class, public access off.
2. Bucket → Settings → Object lifecycle rules. Add three rules that delete objects:

   | Prefix | Delete after |
   |---|---|
   | `weekly/` | 84 days |
   | `monthly/` | 365 days |
   | `yearly/` | 1825 days |

3. Bucket → Settings → Bucket lock rules. Add three rules, each a few days shorter than its lifecycle rule.
   A leaked token can then not overwrite or delete a dump:

   | Prefix | Keep for |
   |---|---|
   | `weekly/` | 80 days |
   | `monthly/` | 360 days |
   | `yearly/` | 1820 days |

4. In the **existing** bucket `nearyou-media-staging`, for the prefix `deletion-log/`, add a lock rule
   that keeps objects for 2557 days (7 years) and a lifecycle rule that deletes them after 2558 days.
   Set the prefix on both: without it they would also apply to data exports.
5. R2 → Manage API tokens → create two tokens. Keep the pages open, because the script asks for their values.

   | Token | Permission | Buckets |
   |---|---|---|
   | `nearyou-backup-staging` | Object Read & Write | `nearyou-backups-staging` only |
   | `nearyou-restore-staging` | Object Read only | `nearyou-backups-staging` and `nearyou-media-staging` |

Then, with Docker running:

```bash
dev/scripts/provision-backup-staging.sh
```

It builds the image, creates the secret slots, the two service accounts, the `backup_app` login, the
two jobs and their schedules. Save the age private key in your password manager when it says so: without
that key no backup can be read. Re-run the script after any change under `dev/backup/`. A re-run keeps
every slot that exists, so it never replaces the age key.

## Run a drill

On staging. It runs the backup job and then the restore check, and prints their timings:

```bash
dev/scripts/provision-backup-staging.sh --drill
```

On your machine, with throwaway containers and keys only. CI runs the same script on
pull requests that change `dev/backup/`, a migration, the hard-delete worker or `ci.yml`:

```bash
dev/backup/local-drill.sh
```

A job that fails shows up as a failed execution of the Cloud Run Job. Nothing sends an alert yet; that
comes with production alerting.

| `event=db_restore` problem | Meaning |
|---|---|
| `is the backup job running?` | The newest backup is older than 8 days. |
| `is dated in the future` | The backup job did not write that object. Treat the writing token as leaked: revoke it, and restore an older dump with `BACKUP_KEY`. |
| `is the hard-delete worker publishing it?` | A deletion in the dump is missing from the off-site log. Look for `event=deletion_log_publish status=failed` in the API logs. In a real restore, people deleted after the dump may then be live again: find out who first, and only then continue with `RECONCILE_ONLY=1 ALLOW_INCOMPLETE_LOG=1`. |
| `reconciliation left a deleted account live` | `reconcile.sql` is wrong. Do not use the restored database. |

## Restore for real

Use this when the database is lost or its content is damaged.

**Supabase's own daily backup** (production, damage less than 7 days old) is quicker, but it brings deleted
accounts back just the same. Do step 1, restore it in the Supabase dashboard, then run the command of step 4
with `RECONCILE_ONLY=1` and `RESTORE_DSN` set to that database. Continue with step 5, then 8 to 10.

**From our own dump:**

1. Stop traffic: set the Cloud Run service to zero instances, and pause every Scheduler job. If the old
   database still answers, export `deletion_requests` and `deletion_log` first: requests and cancellations
   made after the dump exist nowhere else.
2. Create an empty Postgres 17 with PostGIS, `pg_trgm` and `btree_gist` available. Never use the damaged
   database as the target. The script refuses one that already holds app tables.
3. Get the private key and the read-only R2 token from Secret Manager. If the project is gone, take the
   key from your password manager and create a new token.
4. Restore. The variables are listed at the top of [`restore-reconcile.sh`](/dev/backup/restore-reconcile.sh).
   `RESTORE_DSN` is the new database, as its owner (`postgres` on Supabase), without the password: that
   goes in `PGPASSWORD`. For a dump other than the newest, set `BACKUP_KEY`.

   Build the image with `docker build --platform linux/amd64 -t nearyou-backup dev/backup`, export the
   variables in your shell, and pass them by name so that no value is on the command line:

   ```bash
   docker run --rm --platform linux/amd64 -e BACKUP_BUCKET -e DELETION_LOG_BUCKET -e AWS_ENDPOINT_URL \
     -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e AGE_IDENTITY -e RESTORE_DSN -e PGPASSWORD \
     -e RECONCILE_ONLY -e ALLOW_INCOMPLETE_LOG -e BACKUP_KEY nearyou-backup /backup/restore-reconcile.sh
   ```

5. Wait for `event=db_restore status=ok`. Anything else means the database must not be used: drop it
   and start again. Look at `retombstoned=`: it should be about the number of accounts deleted since the
   dump. A much larger number means false entries in the log. Remove those and start again.
6. On a new Supabase project, run
   [`V45__realtime_participant_check.sql`](/backend/ktor/src/main/resources/db/migration/V45__realtime_participant_check.sql) again. Its policy on
   `realtime.messages` is in Supabase's schema, which the dump leaves out. Then run
   `dev/scripts/supabase-api-roles-check.sql` and expect `ok = t`.
7. Put the new host in the database secret slots and run the login scripts
   (`provision-main-app-staging.sh`, `provision-admin-app-staging.sh`, `provision-backup-staging.sh`).
   The dump brings the roles' grants, not their passwords.
8. The restore also brought back old security decisions. Before you start the service:
   - sign everyone out, because sessions ended after the dump work again:
     `UPDATE users SET token_version = token_version + 1; DELETE FROM refresh_tokens; DELETE FROM admin_sessions;`
   - re-apply suspensions, bans, takedowns and admin account changes made after the dump. The audit-log
     rows about them are gone too, so use your own notes.
9. Start the service, check `/health/ready`, sign in, then resume the Scheduler jobs.
10. Tell users what is missing. Everything after the dump is gone: new accounts, posts and messages. Single
    posts or replies deleted after the dump are back, because only **account** deletions are replayed.
    Pending deletion requests start their 30 days again, so nobody who cancelled after the dump is deleted.
    Anyone who asked for deletion after the dump has to ask again.

**Lost or leaked private key.** If you still have the old key, save it in your password manager first: the
dumps made so far need it. Then create a new one (delete the slot `staging-backup-age-private-key`, re-run
the provisioning script) and run the backup job right away. If the old one leaked, anyone who also has the bucket can read them, so revoke the R2 token as well.

**Not tried yet:** steps 1–3 and 6–10 against a new Supabase project. The drills cover the dump, the
encryption, the restore and the reconciliation.

## Drill record

| Date | Where | Dump | Backup | Restore + reconcile | Result |
|---|---|---|---|---|---|
