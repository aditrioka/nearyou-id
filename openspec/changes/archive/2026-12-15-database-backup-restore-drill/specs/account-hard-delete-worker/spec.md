## MODIFIED Requirements

### Requirement: deletion_log schema (append-only)

Migration `V27__deletion_requests.sql` (alongside `deletion_requests`) SHALL create an append-only `deletion_log` table recording every executed hard-delete, so the backup-restore reconciliation ("no tombstoned user resurrected", `database-backup`) has a queryable source of truth:

```sql
CREATE TABLE deletion_log (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    executed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    source VARCHAR(32) NOT NULL
);
```

`user_id` MUST NOT carry an FK to `users` (the row must survive a future true row-purge of the tombstoned user). The DB role grants SHALL make this table append-only at the application role (`main_app`: no UPDATE, DELETE or TRUNCATE) consistent with the audit-log posture. The table is the authoritative record while the database lives; its off-site copy (7-year retention, `docs/06` § Retention) is what survives the loss or restore of the database (see "Hard-delete worker publishes the deletion log off-site").

#### Scenario: deletion_log exists with no FK on user_id
- **WHEN** the migration set is applied and `deletion_log` is inspected
- **THEN** the table exists with `id, user_id, executed_at, source` AND `user_id` has no foreign key to `users`

#### Scenario: deletion_log is append-only at the application role
- **WHEN** the application DB role (`main_app`) attempts `UPDATE`, `DELETE` or `TRUNCATE` on `deletion_log`
- **THEN** the operation is denied (only `INSERT`/`SELECT` are granted), mirroring the `admin_actions_log` immutable-audit posture

## ADDED Requirements

### Requirement: Hard-delete worker publishes the deletion log off-site

After its deletions are committed, every worker run, and every immediate deletion that tombstoned an account, SHALL write the `deletion_log` rows of the last 30 days as one new JSONL object under `deletion-log/<yyyy>/<MM>/<dd>/` in the configured object store, one line per row with exactly `id`, `user_id`, `executed_at` and `source`. Each write MUST use a key that has not been used before, so that the bucket can forbid overwriting. A run with nothing due MUST still publish when such rows exist, so that a copy that failed earlier is made up for. With no rows in the window it writes nothing.

Publishing MUST NOT affect the deletions: a store that fails, hangs (bounded by a timeout) or is not configured MUST NOT fail the run, change its result, or change the response to Apple's server-to-server call. A failure SHALL be logged with a count and an error class, and no user id.

#### Scenario: A hard delete reaches the off-site log
- **WHEN** the worker hard-deletes a user
- **THEN** one new object under `deletion-log/` holds that deletion's row with the values stored in the table

#### Scenario: A failed copy is repaired by the next run
- **WHEN** the object store rejects the write AND the worker runs again later with nothing due
- **THEN** the first run still reports its deletion AND the second run writes an object that contains it

#### Scenario: The object store hangs
- **WHEN** the write does not return
- **THEN** the run ends after the timeout with the user tombstoned

#### Scenario: The object store is not configured
- **WHEN** no object store is configured
- **THEN** nothing is written AND the deletion succeeds

#### Scenario: An immediate deletion is published too
- **WHEN** an Apple account-deleted event tombstones a user
- **THEN** the off-site log receives that deletion without waiting for the daily run

#### Scenario: Old entries are not repeated forever
- **WHEN** a `deletion_log` row is older than 30 days
- **THEN** later runs do not include it
