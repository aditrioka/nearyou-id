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

| Message | Meaning |
|---|---|
| `is the backup job running?` | The newest backup is older than 8 days. To restore it anyway, name it with `BACKUP_KEY`. |
| `is dated in the future` | The backup job did not write that object, so the writing token has leaked: see § Leaked token. To restore an older dump, name it with `BACKUP_KEY`. |
| `is the hard-delete worker publishing it?` | A deletion in the dump is missing from the off-site log. Look for `event=deletion_log_publish status=failed` in the API logs. In a real restore, people deleted after the dump may then be live again. Find out who first (the export from step 1 shows it). Only then continue with `RECONCILE_ONLY=1 ALLOW_INCOMPLETE_LOG=1`. |
| `reconciliation left a deleted account live` | `reconcile.sql` is wrong. Do not use the restored database. |

## Restore for real

Use this when the database is lost or its content is damaged.

**Supabase's own daily backup** (production, damage less than 7 days old) is quicker, but it brings deleted
accounts back just the same. Do step 1, restore it in the Supabase dashboard, then do steps 3 and 4 with
`RECONCILE_ONLY=1` and `RESTORE_DSN` set to that database. Continue with step 5, then 8 to 10.

**From our own dump:** do all steps.

1. Stop traffic. The first command blocks every request from outside, the others pause the jobs that are
   running now and remember which ones those were:

   ```bash
   gcloud run services update nearyou-backend-staging --ingress=internal --region=asia-southeast1 --project=nearyou-staging
   ```

   ```bash
   gcloud scheduler jobs list --location=asia-southeast1 --project=nearyou-staging --filter=state:ENABLED --format='value(name.basename())' > ~/nearyou-paused-jobs.txt
   ```

   ```bash
   for J in $(cat ~/nearyou-paused-jobs.txt); do gcloud scheduler jobs pause "$J" --location=asia-southeast1 --project=nearyou-staging; done
   ```

   `https://api-staging.nearyou.id/health/live` must no longer answer 200. If the old database still
   answers, export `deletion_requests` and `deletion_log` (dashboard → Table Editor → Export). Requests
   and cancellations made after the dump exist nowhere else, and step 10 needs them.
2. Create an empty Postgres 17 with PostGIS, `pg_trgm` and `btree_gist` available, for example a new
   Supabase project. Never use the damaged database as the target. The script refuses one that already
   holds app tables.
3. Set the variables in your shell. This puts no value on the screen:

   ```bash
   slot() { gcloud secrets versions access latest --secret="staging-$1" --project=nearyou-staging; }
   export BACKUP_BUCKET=nearyou-backups-staging DELETION_LOG_BUCKET="$(slot r2-bucket-name)"
   export AWS_ENDPOINT_URL="https://$(slot r2-account-id).r2.cloudflarestorage.com"
   export AWS_ACCESS_KEY_ID="$(slot r2-backup-read-access-key-id)" AWS_SECRET_ACCESS_KEY="$(slot r2-backup-read-secret-access-key)"
   export AGE_IDENTITY="$(slot backup-age-private-key)"
   export RESTORE_DSN='postgresql://USER@HOST:5432/postgres?sslmode=require'
   read -rs PGPASSWORD && export PGPASSWORD
   ```

   - `USER` and `HOST`: on Supabase, take the **session pooler** from the project's Connect dialog (port
     5432, user `postgres.<project ref>`). The direct host works over IPv6 only, which a Docker container
     on a Mac usually lacks.
   - The last line waits for the database owner's password. Paste it and press Enter.
   - If the Google Cloud project is gone, take the age key from your password manager and create a new
     read-only R2 token (§ One-time setup, step 5).
   - For a dump other than the newest, also `export BACKUP_KEY=weekly/…`.
4. Restore:

   ```bash
   docker build --platform linux/amd64 -t nearyou-backup dev/backup
   ```

   ```bash
   docker run --rm --platform linux/amd64 -e BACKUP_BUCKET -e DELETION_LOG_BUCKET -e AWS_ENDPOINT_URL \
     -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e AGE_IDENTITY -e RESTORE_DSN -e PGPASSWORD \
     -e RECONCILE_ONLY -e ALLOW_INCOMPLETE_LOG -e BACKUP_KEY nearyou-backup /backup/restore-reconcile.sh
   ```

5. Wait for `event=db_restore status=ok`. Until you see it, the database must not be used.
   - It stopped **before** `step=restored`: fix the cause and run the command again.
   - It stopped **after** `step=restored`: look the message up in the table above, fix the cause, then
     `export RECONCILE_ONLY=1` and run the command again. That replays the log and repeats every check.
   - Look at `retombstoned=`. It should be about the number of accounts deleted since the dump. A much
     larger number means false entries in the log, and live accounts were erased in this copy. Lift the
     lock rule on `deletion-log/` in the Cloudflare dashboard, delete the false objects, put the rule back,
     and start again from the backup, in an empty database. Then see § Leaked token.
6. On a new Supabase project, run
   [`V45__realtime_participant_check.sql`](/backend/ktor/src/main/resources/db/migration/V45__realtime_participant_check.sql) again. Its policy on
   `realtime.messages` is in Supabase's schema, which the dump leaves out. Then run
   `dev/scripts/supabase-api-roles-check.sql` and expect `ok = t`.
7. On a new Supabase project, add a new version to each of these slots: `staging-db-url`, `staging-db-user`,
   `staging-db-password`, `staging-supabase-url`, `staging-supabase-jwt-secret` and
   `staging-supabase-service-role-key`. Then run the login scripts (`provision-main-app-staging.sh`,
   `provision-admin-app-staging.sh`, `provision-backup-staging.sh`), because the dump brings the roles'
   grants, not their passwords. Deploy staging again so that the service reads the new values.
8. The restore also brought back old security decisions. Before you let traffic in:
   - sign everyone out, because sessions ended after the dump work again:
     `UPDATE users SET token_version = token_version + 1; DELETE FROM refresh_tokens; DELETE FROM admin_sessions;`
   - re-apply suspensions, bans, takedowns and admin account changes made after the dump. The audit-log
     rows about them are gone too, so use your own notes. This includes admin passkeys: one removed after
     the dump works again, so remove it again, and one added after it has to be registered again.
9. Let traffic in again, check `https://api-staging.nearyou.id/health/ready`, sign in, then resume the jobs
   you paused:

   ```bash
   gcloud run services update nearyou-backend-staging --ingress=all --region=asia-southeast1 --project=nearyou-staging
   ```

   ```bash
   for J in $(cat ~/nearyou-paused-jobs.txt); do gcloud scheduler jobs resume "$J" --location=asia-southeast1 --project=nearyou-staging; done
   ```

10. Tell users what is missing. Everything after the dump is gone: new accounts, posts and messages. Single
    posts or replies deleted after the dump are back, because only **account** deletions are replayed.
    Pending deletion requests start their 30 days again, so nobody who cancelled after the dump is deleted.
    If such an account was inside its 72-hour privacy window, its posts stay hidden until then too.
    Anyone who asked for deletion after the dump has to ask again, unless you have the export from step 1:
    then add those requests to `deletion_requests` yourself.

Close the shell afterwards, so that the key and the passwords are gone from it.

## Leaked token or key

**R2 token.** Revoke it in the Cloudflare dashboard and create a new one (§ One-time setup, step 5). Delete
its two slots, then run `provision-backup-staging.sh`, which asks for the new values. It keeps slots that
exist, so without the deletion the jobs would go on with the dead token.

| Token | Its slots |
|---|---|
| `nearyou-backup-staging` | `staging-r2-backup-access-key-id`, `staging-r2-backup-secret-access-key` |
| `nearyou-restore-staging` | `staging-r2-backup-read-access-key-id`, `staging-r2-backup-read-secret-access-key` |

If someone stored an object of their own, the lock rule protects it too, and one dated in the future makes
every monthly check fail. Lift the rule in the dashboard, delete the object, put the rule back.

**Lost or leaked age key.** If you still have the old key, save it in your password manager first: the
dumps made so far need it. Delete the slot `staging-backup-age-private-key`, run the provisioning script,
which creates a new key, and run the backup job right away. If the old key leaked, whoever can also read
the bucket can open the old dumps. Both R2 tokens can read it, so replace both.

**Not tried yet:**

- The restore into a real Supabase project, and steps 1 to 3 and 6 to 10. The drills cover the dump, the
  encryption, the restore and the reconciliation.
- Replaying a real deletion on staging. Nobody has been deleted there, so the API has not written an
  off-site copy yet and the staging drill replayed an empty log. The local drill does replay deletions.
  After the first real deletion, look for `event=deletion_log_publish status=ok` in the API logs, then run
  the drill again and expect `log_entries=1`. If the copy is missing after two days, the monthly check fails.

## Drill record

| Date | Where | Dump | Backup | Restore + reconcile | Result |
|---|---|---|---|---|---|
| 2026-12-15 | staging | 24 MB, 51 MB database, schema V49 | 18 s | 18 s | Passed on the first run, 2.5 minutes with both job starts. 7 users, 111 posts, 180 chat messages restored; deletion log empty. |
