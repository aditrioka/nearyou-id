# database-backup Specification

## Purpose
Keep a copy of the database outside the database account, and make sure that a restore never brings a deleted person back. A weekly job dumps the database as a read-only login, encrypts the dump with a public key and stores it in a private bucket, so the job that can read everything cannot open what it wrote. The restore replays the off-site deletion log before it reports success, and a monthly job and CI exercise that same restore.

The worker that writes the off-site log lives in `account-hard-delete-worker`, the runtime role's grants on `deletion_log` in `database-role-separation`. Production provisioning is a declared later step. Runbook: `dev/docs/backup-restore.md`. Origin: #534 (change `database-backup-restore-drill`).
## Requirements
### Requirement: Scheduled logical backup is encrypted before it leaves the job

A standalone job (not an HTTP endpoint) SHALL dump the application schemas (`public` and `private`, with the extensions they use) with a `pg_dump` of the database server's major version, encrypt the dump with `age` to a public key, and store it in a private object-storage bucket used for backups only. The job MUST NOT hold a credential that can decrypt a backup. It MUST NOT upload anything when the dump or the encryption fails, and MUST fail visibly (a failed job execution) in that case.

#### Scenario: A backup is stored as ciphertext
- **WHEN** the backup job completes
- **THEN** a new object exists under `weekly/` whose stored size equals the encrypted file's size AND whose content is an `age` file

#### Scenario: A failed dump uploads nothing
- **WHEN** `pg_dump` fails (for example on a rejected login)
- **THEN** the job exits non-zero AND no object is written

#### Scenario: A schema or extension missing from the database fails the dump
- **WHEN** one of the named schemas or extensions does not exist
- **THEN** the job fails instead of storing an incomplete dump

### Requirement: The decryption key is never replaced by accident

The operator script SHALL create the private key once, in a Secret Manager slot that only the restore side can read, and SHALL tell the operator to keep a second copy outside Google Cloud. Running the script again MUST NOT change the key, because every earlier backup can be read with that key only. The script MUST NOT print the key, place it in a command line or write it to disk.

#### Scenario: The script runs again
- **WHEN** the operator runs the script while the key slot exists
- **THEN** the slot keeps its version and no new key is created

#### Scenario: The slot exists but cannot be seen
- **WHEN** reading the slot fails, for example for lack of permission
- **THEN** the script stops with an error and the key is unchanged

### Requirement: The backup role can read and nothing else

The backup job SHALL connect as a dedicated login (`backup_app`) whose only privilege is membership in `pg_read_all_data`. It MUST NOT be able to write rows, run DDL, create roles or bypass row-level security. The operator script MUST NOT print its password, place it in a command line or write it to disk.

#### Scenario: The backup role cannot write
- **WHEN** `backup_app` runs `UPDATE users …`
- **THEN** the statement fails with a permission error

#### Scenario: Tables added later are covered
- **WHEN** a later migration adds a table
- **THEN** the next backup contains it with no grant change

### Requirement: Retention is enforced by the bucket, in three tiers

Every run SHALL write a `weekly/` object; the run that falls in the first seven days (UTC) of a month SHALL also write `monthly/`, and in January `yearly/`. Bucket lifecycle rules SHALL expire them after 84 days, 1 year and 5 years. Bucket lock rules, one per prefix and each slightly shorter than its lifecycle rule, SHALL prevent overwriting or deleting a dump, so a leaked backup token cannot destroy the backups. The job itself MUST NOT delete objects.

#### Scenario: First run of a month
- **WHEN** the job runs on day 1 to 7 of a month other than January
- **THEN** it writes the same dump under `weekly/` and `monthly/` and not under `yearly/`

### Requirement: A restore re-applies account deletions before anything is served

The restore procedure SHALL decrypt a backup, restore it in one transaction into a database that holds no application tables, and then replay every entry of the off-site deletion log: each listed account that is live in the restored data MUST end in the same state the hard-delete worker leaves (tombstone, snapshot scrub, cascade deletes, request marked executed, log row present). It MUST write one `admin_actions_log` row (`restore_reconciliation`, system actor) with the counts. The log MUST be read before anything is restored, so an unreadable log stops the restore with the target untouched. The restore MUST fail when any listed account is still live after the replay, and when the off-site log lacks a deletion that the dump itself records and that is more than 2 days old, unless the operator overrides that explicitly.

Whether a listed account was private SHALL be taken from the log (`private`), not from the restored row: the backup can be older than the person's last change of the setting. The log can hold several copies of one entry. A copy with the value wins over one without it, and an entry that has no value in any copy counts as private.

A deletion request that is still in its grace period in the restored data MUST start that period again (30 days from the restore), because a cancellation made after the dump is lost and the deletion would be irreversible. Requests with source `apple_s2s_account_delete` have no grace period and stay due.

An account with a pending request and a non-NULL `privacy_flip_scheduled_at` in the restored data MUST have that window moved to 30 days after its latest `scheduled_hard_delete_at`, also when the window looks over: the restored data cannot tell whether the profile had become public, and private is the safe side.

Error output MUST NOT contain row data.

#### Scenario: An account deleted after the backup stays deleted
- **WHEN** a backup holds a live account AND the deletion log lists it AND the restore runs
- **THEN** the account is tombstoned with its PII erased AND its tokens, follows, blocks, push tokens, notifications and login events are gone AND its posts remain, anonymised

#### Scenario: A request cancelled after the backup does not delete the account
- **WHEN** the dump holds a pending deletion request that is due AND the person cancelled it after the dump
- **THEN** after the restore the request is due no earlier than 30 days from then

#### Scenario: Other accounts are untouched
- **WHEN** the restore runs
- **THEN** an account that is not in the deletion log keeps its profile, sessions and login events

#### Scenario: The reconciliation equals the worker
- **WHEN** two identical accounts are deleted, one by the hard-delete worker and one by the reconciliation
- **THEN** the resulting user row and the number of rows referencing the user are the same in every table

#### Scenario: The person turned private after the backup
- **GIVEN** a backup with a live account whose profile is public, and a log entry for it with `private = true`
- **WHEN** the restore runs
- **THEN** the account's row has `private_profile_opt_in = TRUE` AND `privacy_flip_scheduled_at IS NULL`

#### Scenario: The account was public when it was deleted
- **GIVEN** a backup with a live, effectively private account, and a log entry for it with `private = false`
- **WHEN** the restore runs
- **THEN** the account's row has `private_profile_opt_in = FALSE` AND `privacy_flip_scheduled_at IS NULL`

#### Scenario: A pending deletion starts its wait again
- **GIVEN** a backup with an account whose deletion is pending and whose privacy window is set, still running or already over
- **WHEN** the restore moves `scheduled_hard_delete_at` to 30 days from now
- **THEN** `privacy_flip_scheduled_at` is 30 days after the new `scheduled_hard_delete_at`

#### Scenario: A log entry without the private value
- **GIVEN** a live account in the backup that the log lists, with no `private` value in any copy of the entry
- **WHEN** the restore runs
- **THEN** the account's row has `private_profile_opt_in = TRUE`

#### Scenario: The database was restored by other means
- **WHEN** the platform's own backup was restored AND the procedure runs in its replay-only mode against that database
- **THEN** the deletion log is replayed and checked the same way, without restoring a dump

#### Scenario: The deletion log cannot be read
- **WHEN** the deletion-log bucket is missing or access is denied
- **THEN** the restore stops AND no table is created in the target

#### Scenario: A database with data is refused
- **WHEN** the target already holds application tables
- **THEN** the restore stops before changing it

#### Scenario: A forged backup cannot run programs
- **WHEN** someone who holds only the bucket's write token stores an object of their own
- **THEN** an object dated in the future is refused AND the throwaway restore runs as a role without superuser, so the dump cannot execute programs or read files in the job that holds the private key

#### Scenario: A damaged or foreign backup is refused
- **WHEN** the object is truncated, or was encrypted for another key
- **THEN** decryption fails AND nothing is restored

### Requirement: The restore is exercised on a schedule and in CI

A monthly job SHALL restore the newest backup into a throwaway database inside its own container, reconcile it, and run smoke checks (schema version, row counts, index validity, a spatial query). It MUST fail when the newest backup is older than 8 days. It MUST NOT hold a credential for any live database or one that can write to object storage. CI SHALL run the full cycle (migrate, back up, delete an account, restore, reconcile) against throwaway containers on every pull request that changes the backup code, a migration, the hard-delete worker or the CI workflow.

#### Scenario: The backup job has silently stopped
- **WHEN** the newest `weekly/` object is older than 8 days
- **THEN** the check fails and names the age

#### Scenario: The off-site deletion log has silently stopped
- **WHEN** the newest backup contains a 3-day-old `deletion_log` row that is not in the off-site log
- **THEN** the check fails and says how many are missing

#### Scenario: A migration the dump does not cover
- **WHEN** a pull request adds a schema object that breaks the dump or the restore
- **THEN** the CI drill fails on that pull request

### Requirement: Production backup provisioning is deferred

The production bucket, slots, service accounts, jobs and failure alerts SHALL NOT be provisioned by this capability's first change: no production project exists, and production spend is gated (docs/08 Open Decision #36). Production bootstrap MUST provision them and pass one restore check before real users' data is accepted.

#### Scenario: Staging only
- **WHEN** this change ships
- **THEN** the provisioning script targets staging AND docs/08's pre-launch list still carries the production backup and restore test

