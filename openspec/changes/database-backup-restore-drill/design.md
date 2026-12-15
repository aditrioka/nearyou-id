## Context

Checked read-only on staging on 2026-12-15: PG 17.6, 51 MB, PostGIS 3.3.7 / `pg_trgm` / `btree_gist` in `public`, RLS off on every public table, `deletion_log` empty, no backup bucket, slot, job or service account. `postgres` is not a superuser but holds ADMIN on `pg_read_all_data` and CREATEROLE. Tables are owned by `postgres`; `private` holds V45's realtime helper. Since #657 the API runs as `main_app`.

R2 facts (Cloudflare docs, 2026-12-15): no object versioning; bucket lock rules block overwrite and delete per prefix and win over lifecycle rules; tokens can be limited to one bucket; the free tier is 10 GB.

## Goals / Non-Goals

**Goals:** a backup outside the Supabase account; a restore that has been run, with timings; a deleted account stays deleted after a restore; no single credential that can both write and read backups.

**Non-Goals:** PITR or an RPO under a week on staging; production resources (Bucket 2); failure alerts to Slack (no channel exists in any environment; production alerting is Bucket 2); backing up R2 media objects or Supabase's own schemas.

## Decisions

### D1: Cloud Run Job in its own image, not a backend endpoint

docs/06 already rules out an `/internal/*` route. A dump needs `pg_dump` of the server's major version, can outlive an HTTP timeout, and must not share a process or identity with the API. `postgis/postgis:17-3.5-alpine` has the right `pg_dump` **and** can be the restore target, so one image does both. `age` and `aws-cli` come from Alpine.

*Rejected:* GitHub Actions cron (database credentials in a second place, runner egress), Supabase's own backups only (not on Free; same blast radius).

### D2: `backup_app` holds `pg_read_all_data` and nothing else

`pg_dump` needs SELECT on every table and sequence, including ones later migrations add. `pg_read_all_data` is exactly that. Alternatives: per-table grants (a forgotten one breaks the dump after some later migration), `postgres` (a leaked backup job could drop the database). It has no BYPASSRLS: RLS is off on `public`, and if that changes `pg_dump` refuses to run rather than dump a filtered table.

The role is created by the operator script, not a migration: it is a login with a password, and local and CI databases do not need it.

### D3: Encrypt to a public key; split the two sides

`age -r` means the backup job holds no secret that decrypts. The backup service account reads the R2 token and the `backup_app` password; the restore service account reads the private key and R2 tokens and **no** database password. Neither can do the other's job. The R2 token is shared: R2 tokens are per bucket, not per prefix, and a lock rule on the bucket stops either side from overwriting or deleting an existing dump.

The encrypted file is completed on local disk before upload. A pipe straight into `aws s3 cp -` would store a truncated, valid-looking object when `pg_dump` dies.

### D4: Retention by prefix, enforced by R2

`weekly/` 84 days, `monthly/` 1 year, `yearly/` 5 years as lifecycle rules. The weekly run in the first seven days of a month also writes `monthly/`, in January `yearly/`. The job needs no delete logic, so it needs no delete right.

### D5: The table stays the source, R2 gets copies

The worker writes `deletion_log` in the deletion's own transaction, as today. After the commits it uploads the last 30 days of rows as one new object. If an upload fails, the next daily run repeats those rows, so a gap needs 30 days of failures in a row, each logged. The reader de-duplicates on `id`.

- *Publish inside the transaction:* an R2 outage would then block legally required deletions.
- *Append to a daily object:* S3 has no append; read-modify-write loses entries in a race and is incompatible with a lock rule.
- *An outbox column:* more state for the same result at this volume.

It goes to the existing media bucket, so the API needs no new credential. The lock rule covers only `deletion-log/`. The object holds `id`, `user_id`, `executed_at` and `source`: no name, email or content. It is kept 7 years, longer than any backup (docs/06).

### D6: Reconcile is SQL next to the restore script, kept equal by a test

A restore has to work when the API does not, so it cannot call the Kotlin worker. `reconcile.sql` repeats the worker's tombstone, snapshot scrub and cascade. The cost is duplication. `BackupReconcileParityTest` pays it: it compares table and column names in both sources, then runs both on identical people and compares the rows left in every table that references `users`.

It replays the whole log instead of a time range. An entry older than the dump finds an account that is already tombstoned and does nothing, so a wrong clock cannot skip one.

### D7: The drill restores into the container, never near staging

The monthly job starts Postgres on a Unix socket inside its own container. No personal data leaves the job and no second database has to be paid for or cleaned up. With `RESTORE_DSN` the script restores into a given database and refuses one that already holds app tables.

The check fails when the newest backup is older than 8 days, so a backup job that silently stopped is noticed.

### D8: No daily schema-only dump

docs/04 layer 3 exists to rebuild an empty schema. The Flyway migrations do that from git, and CI proves it on every PR. The weekly dump also contains the schema.

### D9: `deletion_log` grants

V47 granted `main_app` DML on every table except the ones it lists. The log that decides who stays deleted should not be editable by the API, and the shipped spec says so. The migration revokes UPDATE, DELETE and TRUNCATE. The owner keeps them (tests clean up through the migrator connection).

## Risks / Trade-offs

- **Up to a week of data is lost in a restore on staging.** Accepted for synthetic data. Production adds Supabase's daily backups; the cron is one line.
- **Other deletions after the dump come back.** Only account deletions are replayed. A post deleted after the dump is live again after a restore. The runbook says so and has the operator announce it.
- **Losing the age key loses every backup.** The script tells the operator to keep a copy in the password manager.
- **Supabase's `realtime.messages` policy is not in the dump** (it lives in Supabase's schema). The runbook re-applies V45's policy on a new Supabase project.
- **`/tmp` on Cloud Run is memory.** Fine for dumps far below 1 GB; the script marks the ceiling.

## Migration Plan

1. Merge. The migration revokes grants nobody uses. The worker starts writing log objects to the existing bucket.
2. The operator creates the bucket, rules and token, then runs `provision-backup-staging.sh`, then `--drill`.
3. Record the timings in the runbook.

Rollback: pause the two Scheduler jobs. The worker change never fails a deletion, so it needs no switch.
