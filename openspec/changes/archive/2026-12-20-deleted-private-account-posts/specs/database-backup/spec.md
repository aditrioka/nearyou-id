## MODIFIED Requirements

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
