## 1. Before code

- [x] 1.1 Operator decides D4 (Premium ends while the deletion is pending): option A without a guard, 2026-12-18
- [x] 1.2 Tests first: the new feed cases fail on the unchanged code

## 2. Backend

- [x] 2.1 `EffectivePrivateSql`: the deleted arm (D1)
- [x] 2.2 `AccountHardDeleteWorker`: the tombstone records the outcome and clears the window (D1)
- [x] 2.3 `SubscriptionEventRepository`: `EXPIRATION` schedules no flip for a deleted account (D3)
- [x] 2.4 `AdminPrivacyFlipsRepository` and the route message: a deleted account's row is cleared, never flipped (D3)
- [x] 2.5 `PrivateProfileRepository`: both writes skip a deleted row (D3)
- [x] 2.6 A pending deletion extends the window; the webhook applies it too and then sends no flip warning; a window that passed while the account read as premium starts again (D4)
- [x] 2.7 Restoring the account starts a fresh 72 hours and writes the warning in the same transaction; the push goes out after the commit (D4)
- [x] 2.8 The deletion log carries `private`; `restore-reconcile.sh` and `reconcile.sql` take it from there (D7)
- [x] 2.9 `JdbcUserFollowsRepository.followInTx` locks both accounts and refuses a deleted one (D2)
- [x] 2.10 `dev/backup/reconcile.sql`: a pending request that starts again moves its window too (D4, D7)

## 3. Tests

Database tests unless another kind is named.

- [x] 3.1 `DeletedPrivateAccountFeedTest`, through the real worker, webhook service and flip worker, on Nearby, Global, the guest feed and the liked list, each with a public control post: private and the Premium ends after the deletion; deleted inside the 72-hour window that then ends; billing retry; a public account stays listed; a Free account with an old opt-in stays listed; a renewal and a second expiration after the deletion change nothing
- [x] 3.2 Same test: an account deleted before this change (opt-in on, Free, window over) is hidden
- [x] 3.3 Same test: a post of a deleted private account still opens by its id
- [x] 3.4 Waiting period (D4): the Premium ends during the wait, the posts stay hidden on day 4 and after the deletion; the same when an old window passed while the account read as premium; a request inside a running window; `consent-revoked`, and `account-delete` before its immediate run; a public account (no opt-in, or the window over) is unchanged by a request and its posts stay listed after the deletion
- [x] 3.5 Restore (D4): the window is 72 hours from the restore, one warning with that date is written and dispatched, and the posts are public after it ends; a restore with Premium still active, with a public profile, or with an Apple request still pending, changes nothing and sends nothing; a warning that cannot be written rolls the restore back
- [x] 3.6 Waiting period: turning the private profile off makes the posts public at once and the deletion records public; renewing clears the window
- [x] 3.7 Concurrency (D4): a deletion request and an `EXPIRATION` that overlap on an account without a window, in both commit orders, end with the window extended; a restore that overlaps an `EXPIRATION` ends with 72 hours
- [x] 3.8 `AccountHardDeleteWorkerTest`: the case that pinned "the tombstone keeps the privacy state" now pins the recorded outcome for each state
- [x] 3.9 `RevenueCatWebhookRoutesTest`: no flip and no warning for a deleted account, with and without a stored window. `PendingDeletionPrivacyTest`: no flip warning while a deletion is pending, and `subscription_expired` is still written; a second expiration does not revive a window that is over
- [x] 3.10 `AdminPrivacyFlipResolveRouteTest`: the soft-deleted case now expects `cleared`, the opt-in kept, and a message that names a deleted account
- [x] 3.11 `UserPrivateProfileRoutesTest` or a repository test: a write to a deleted row changes nothing
- [x] 3.12 `BackupReconcileParityTest`: thirteen tombstone columns; the private state comes from the log (turned private or public after the backup, no value); a pending request that starts again (D4)
- [x] 3.13 Source test: exactly the known writes of `private_profile_opt_in` exist, also from a `SET` clause built in pieces
- [x] 3.14 `DeletionLogPublishTest`: the line carries `private`, also after the Premium ended
- [x] 3.15 `FollowEndpointsTest`: a follow that overlaps the hard delete of the target or of the follower, with the delete first and with the follow first, leaves no edge; when the delete came first the follow is refused, and the route answers the constant `404`
- [x] 3.16 `dev/backup/local-drill.sh`: the deleted person is private in the dump and public in the log, and the first copy of the entry has no value

## 4. Query plans

- [x] 4.1 Nearby, Global and the guest feed before and after, at 10 % and 90 % private authors (D6)

## 5. Docs

- [x] 5.1 `docs/05`: § Effective private, § Privacy Flip Worker, § Deletion Requests Schema
- [x] 5.2 `docs/01` § Payment Stack, `docs/02` § Privacy Downgrade Flow and `docs/03` § Downgrade flow: the pending-deletion exception (D4); `docs/06` § Account Deletion (removes the open question #718); `docs/07` § Privacy Flip Monitor
- [x] 5.3 `docs/08`: the privacy-write allowlist, the 72-hour lifecycle and its test line. `docs/04` § Backup Strategy: the log's `private` field (D7). `docs/04` and `dev/docs/backup-restore.md`: a restore moves the window too (D4, D7). `docs/05` § search query and § notification catalog
- [x] 5.4 `openspec/project.md`: the privacy-flag write rule gains the deletion worker (`@allow-privacy-write: deletion`)
- [x] 5.5 At archive: the Purpose text of `account-hard-delete-worker`, `private-profile`, `admin-privacy-flip-monitor` and `account-deletion`

## 6. Verify and ship

- [x] 6.1 Local gate on fresh containers (docs/13 §5)
- [x] 6.2 Four-lens review and one regression scan; the review line is in the PR body
- [x] 6.3 Evidence from a local backend with synthetic accounts: the real feed responses before and after the Premium ends
- [x] 6.4 Backup restore drill passes locally (`dev/backup/local-drill.sh`); CI repeats it, because the worker and `reconcile.sql` change
- [x] 6.5 Archive on the same PR
