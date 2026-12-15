# Database backup and restore

Every week a Cloud Run Job dumps the database, encrypts the dump and stores it in a private R2
bucket. Every month a second job restores the newest dump into a throwaway Postgres inside its own
container and checks it. Design: [`docs/04-Architecture.md` § Backup Strategy](/docs/04-Architecture.md#backup-strategy-cloud-run-jobs).
Spec: `database-backup`. Code: [`dev/backup/`](/dev/backup/).

| Job (staging) | When (WIB) | Can read | Cannot |
|---|---|---|---|
| `nearyou-backup-staging` | Sunday 02:00 | the database, as `backup_app` (read-only) | decrypt a backup, write to the database |
| `nearyou-backup-verify-staging` | the 1st, 03:00 | the backups, the private key, the deletion log | reach any live database |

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

3. Bucket → Settings → Bucket lock rules. Add one rule without a prefix that keeps objects for 80 days.
   Nobody holding the token can then overwrite or delete a dump younger than that.
4. In the **existing** bucket `nearyou-media-staging`, add a lock rule for the prefix `deletion-log/`
   that keeps objects for 2555 days (7 years). Set the prefix: without it the rule would also block
   the deletion of expired data exports.
5. R2 → Manage API tokens → create a token with **Object Read & Write**, limited to
   `nearyou-backups-staging`. Keep the page open, because the script asks for its two values.

Then, with Docker running:

```bash
dev/scripts/provision-backup-staging.sh
```

It builds the image, creates the secret slots, the two service accounts, the `backup_app` login, the
two jobs and their schedules. Re-run it after any change under `dev/backup/`. Save the age private key
in your password manager when it says so: without that key no backup can be read.

## Run a drill

On staging. It runs the backup job and then the restore check, and prints their timings:

```bash
dev/scripts/provision-backup-staging.sh --drill
```

On your machine, with throwaway containers and keys only. CI runs the same script on every pull request
that touches code:

```bash
dev/backup/local-drill.sh
```

A job that fails shows up as a failed execution of the Cloud Run Job. Nothing sends an alert yet; that
comes with production alerting.

| `event=db_restore` problem | Meaning |
|---|---|
| `is the backup job running?` | The newest backup is older than 8 days. |
| `is the hard-delete worker publishing it?` | A deletion in the dump is missing from the off-site log. Look for `event=deletion_log_publish status=failed` in the API logs. |
| `reconciliation left a deleted account live` | `reconcile.sql` is wrong. Do not use the restored database. |

## Restore for real

Use this when the database is lost or its content is damaged.

**Supabase's own daily backup** (production, damage less than 7 days old) is quicker, but it brings deleted
accounts back just the same. Do step 1, restore it in the Supabase dashboard, then run the command of step 4
with `RECONCILE_ONLY=1` and `RESTORE_DSN` set to that database. Continue with step 5, then 8 and 9.

**From our own dump:**

1. Stop traffic: set the Cloud Run service to zero instances, and pause every Scheduler job.
2. Create an empty Postgres 17 with PostGIS, `pg_trgm` and `btree_gist` available. Never use the damaged
   database as the target. The script refuses one that already holds app tables.
3. Get the private key and the two R2 tokens from Secret Manager. If the project is gone, use your
   password manager and create new R2 tokens.
4. Restore. The variables are listed at the top of [`restore-reconcile.sh`](/dev/backup/restore-reconcile.sh).
   `RESTORE_DSN` is the new database, as its owner (`postgres` on Supabase). For a dump other than the
   newest, set `BACKUP_KEY`.

   Build the image with `docker build --platform linux/amd64 -t nearyou-backup dev/backup`, export the
   variables in your shell, and pass them by name so that no value is on the command line:

   ```bash
   docker run --rm --platform linux/amd64 -e BACKUP_BUCKET -e DELETION_LOG_BUCKET -e AWS_ENDPOINT_URL \
     -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e DELETION_LOG_ACCESS_KEY_ID -e DELETION_LOG_SECRET_ACCESS_KEY \
     -e AGE_IDENTITY -e RESTORE_DSN -e RECONCILE_ONLY -e BACKUP_KEY nearyou-backup /backup/restore-reconcile.sh
   ```

5. Wait for `event=db_restore status=ok`. Anything else means the database must not be used: drop it
   and start again.
6. On a new Supabase project, run
   [`V45__realtime_participant_check.sql`](/backend/ktor/src/main/resources/db/migration/V45__realtime_participant_check.sql) again. Its policy on
   `realtime.messages` is in Supabase's schema, which the dump leaves out. Then run
   `dev/scripts/supabase-api-roles-check.sql` and expect `ok = t`.
7. Put the new host in the database secret slots and run the login scripts
   (`provision-main-app-staging.sh`, `provision-admin-app-staging.sh`, `provision-backup-staging.sh`).
   The dump brings the roles' grants, not their passwords.
8. Start the service, check `/health/ready`, sign in, then resume the Scheduler jobs.
9. Tell users what is missing. Everything after the dump is gone: new accounts, posts and messages. Single
   posts or replies deleted after the dump are back, because only **account** deletions are replayed.

**Lost or leaked private key.** Create a new one (delete the slot `staging-backup-age-private-key`, re-run
the provisioning script) and run the backup job right away. Old dumps stay readable only with the old
key. If it leaked, anyone who also has the bucket can read them, so revoke the R2 token as well.

**Not tried yet:** steps 1–3 and 6–8 against a new Supabase project. The drills cover the dump, the
encryption, the restore and the reconciliation.

## Drill record

| Date | Where | Dump | Backup | Restore + reconcile | Result |
|---|---|---|---|---|---|
