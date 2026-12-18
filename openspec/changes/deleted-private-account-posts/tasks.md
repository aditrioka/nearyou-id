## 1. Before code

- [ ] 1.1 Operator decides D4 (Premium ends while the deletion is pending)
- [ ] 1.2 Tests first: the new feed cases fail on the unchanged code

## 2. Backend

- [ ] 2.1 `EffectivePrivateSql`: the deleted arm (D1)
- [ ] 2.2 `AccountHardDeleteWorker`: the tombstone records the outcome and clears the window (D1)
- [ ] 2.3 `SubscriptionEventRepository`: `EXPIRATION` schedules no flip for a deleted account (D3)
- [ ] 2.4 `AdminPrivacyFlipsRepository` and the route message: a deleted account's row is cleared, never flipped (D3)
- [ ] 2.5 `PrivateProfileRepository`: both writes skip a deleted row (D3)
- [ ] 2.6 A pending deletion extends the window; the webhook applies it too and then sends no flip warning (D4)
- [ ] 2.7 Restoring the account starts a fresh 72 hours and writes the warning in the same transaction; the push goes out after the commit (D4)
- [ ] 2.8 The deletion log carries `private`; `restore-reconcile.sh` and `reconcile.sql` take it from there (D7)
- [ ] 2.9 `JdbcUserFollowsRepository.followInTx` locks the target and refuses a deleted one (D2)
- [ ] 2.10 `dev/backup/reconcile.sql`: a pending request that starts again moves its window too (D4, D7)

## 3. Tests

Database tests unless another kind is named.

- [ ] 3.1 `DeletedPrivateAccountFeedTest`, through the real worker, webhook service and flip worker, on Nearby, Global, the guest feed and the liked list, each with a public control post: private and the Premium ends after the deletion; deleted inside the 72-hour window that then ends; billing retry; a public account stays listed; a Free account with an old opt-in stays listed; a renewal and a second expiration after the deletion change nothing
- [ ] 3.2 Same test: an account deleted before this change (opt-in on, Free, window over) is hidden
- [ ] 3.3 Same test: a post of a deleted private account still opens by its id
- [ ] 3.4 Waiting period (D4): the Premium ends during the wait, the posts stay hidden on day 4 and after the deletion; a request inside a running window; each Apple source
- [ ] 3.5 Restore (D4): the window is 72 hours from the restore, one warning with that date is written and dispatched, and the posts are public after it ends; a restore with Premium still active, or with an Apple request still pending, changes nothing and sends nothing
- [ ] 3.6 Waiting period: turning the private profile off, or renewing, works as before
- [ ] 3.7 Concurrency (D4): a deletion request and an `EXPIRATION` that overlap on an account without a window, in both commit orders, end with the window extended; a restore that overlaps an `EXPIRATION` ends with 72 hours
- [ ] 3.8 `AccountHardDeleteWorkerTest`: the case that pinned "the tombstone keeps the privacy state" now pins the recorded outcome for each state
- [ ] 3.9 `RevenueCatWebhookRoutesTest`: no flip and no warning for a deleted account; no warning while a deletion is pending
- [ ] 3.10 `AdminPrivacyFlipResolveRouteTest`: the soft-deleted case now expects `cleared`
- [ ] 3.11 `UserPrivateProfileRoutesTest` or a repository test: a write to a deleted row changes nothing
- [ ] 3.12 `BackupReconcileParityTest`: thirteen tombstone columns; the private state comes from the log (turned private or public after the backup, no value); a pending request that starts again (D4)
- [ ] 3.13 Source test: exactly the known files write `private_profile_opt_in`
- [ ] 3.14 `DeletionLogPublishTest`: the line carries `private`, also after the Premium ended
- [ ] 3.15 `FollowEndpointsTest`: a follow that overlaps the hard delete, with the delete first and with the follow first, leaves no edge
- [ ] 3.16 `dev/backup/local-drill.sh`: the deleted person is public in the dump and private in the log

## 4. Query plans

- [x] 4.1 Nearby, Global and the guest feed before and after, at 10 % and 90 % private authors (D6)

## 5. Docs

- [ ] 5.1 `docs/05`: § Effective private, § Privacy Flip Worker, § Deletion Requests Schema
- [ ] 5.2 `docs/02` § Privacy Downgrade Flow; `docs/06` § Account Deletion (removes the open question #718); `docs/07` § Privacy Flip Monitor
- [ ] 5.3 `docs/08`: the privacy-write allowlist, the 72-hour lifecycle and its test line. `docs/04` and `dev/docs/backup-restore.md`: a restore moves the window too (D4, D7). `docs/05` § search query and § notification catalog
- [ ] 5.4 `openspec/project.md`: the privacy-flag write rule gains the deletion worker (`@allow-privacy-write: deletion`)
- [ ] 5.5 At archive: the Purpose text of `account-hard-delete-worker` and `private-profile`

## 6. Verify and ship

- [ ] 6.1 Local gate on fresh containers (docs/13 §5)
- [ ] 6.2 Four-lens review and one regression scan; the review line is in the PR body
- [ ] 6.3 Evidence from a local backend with synthetic accounts: the real feed responses before and after the Premium ends
- [ ] 6.4 Backup restore drill in CI is green (it runs because the worker and `reconcile.sql` change)
- [ ] 6.5 Archive on the same PR
