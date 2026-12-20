## Why

When someone with a private profile deletes their account, their posts stay under "Akun Dihapus" and leave Nearby and Global, because nobody follows the account any more. That lasts only while the stored subscription still makes the account private. Once the Premium ends and its 72-hour window is over, the posts appear in both feeds, to people who could not see them while the account existed ([#718](https://github.com/aditrioka/nearyou-id/issues/718)).

The operator decided on 2026-12-18 to remember at deletion that the account was private and to keep its posts hidden for good. Weekly and monthly plans end within the 30-day waiting period once they are cancelled, so the same has to hold when the Premium ends while the deletion is still pending.

## What Changes

- **Deletion records the outcome.** The hard-delete worker stores whether the account is effectively private at that moment in `private_profile_opt_in` and clears `privacy_flip_scheduled_at`.
- **The shared rule reads it.** `effectivePrivateSql` no longer asks for a Premium subscription once the account is deleted. Every read that uses the fragment follows.
- **Nothing changes it afterwards.** Subscription events no longer schedule a privacy flip for a deleted account, and an admin resolve on a deleted row only clears the schedule.
- **The 72-hour window does not run out while a deletion is pending.** If the Premium ends during the waiting period, the profile stays private until the account is deleted. Restoring the account starts a fresh 72 hours, with the usual warning.
- **An old window does not end the privacy at once.** If a 72-hour window passed while the account still read as Premium, the next `EXPIRATION` starts a fresh 72 hours. This holds for every private account, with or without a deletion.
- **A database restore keeps it.** The off-site deletion log gains the recorded outcome, and `dev/backup/reconcile.sql` takes it from there.
- **No follow slips in during the deletion.** The follow transaction checks again that the account is not deleted, so nobody keeps a follow that opens the posts.

Posts of a deleted account that was public behave as today. Opening a post by its id is not affected (operator decision in #716).

No migration, no new route, no wire change, no new string.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `private-profile`: the formula keeps a deleted account private without a subscription, and the window is held while a deletion is pending.
- `account-hard-delete-worker`: the tombstone records the private state; a deleted private account's posts stay hidden for good.
- `account-deletion`: a pending deletion holds the window, and a restore starts it again with a warning.
- `subscription-billing-webhook`: `EXPIRATION` schedules no flip for a deleted account, and sends no flip warning while a deletion is pending; a window that passed while the account read as Premium starts again.
- `admin-privacy-flip-monitor`: resolving a deleted account's row clears the schedule and keeps the opt-in; an IN_WINDOW row can belong to a pending deletion.
- `database-backup`: the reconciliation takes the private state from the deletion log.
- `follow-system`: a follow that races the hard delete leaves no edge.
- `profile-post-lists`, `user-profile-read`: their copies of the formula become a reference to `private-profile`. No behaviour changes.

## Impact

- **Backend:** `EffectivePrivateSql`, `AccountHardDeleteWorker`, `AccountDeletionRepository` and its service, `SubscriptionEventRepository` and its service, `AdminPrivacyFlipsRepository` and its route message, `PrivateProfileRepository`, `JdbcUserFollowsRepository`.
- **Operations:** `dev/backup/reconcile.sql`, `restore-reconcile.sh` and the local drill; one more field in the off-site deletion log.
- **Mobile, admin panel:** no new surface. The restore warning is the existing `privacy_flip_warning` notification.
- **Docs:** `docs/01` § Payment Stack, `docs/02` § Privacy Downgrade Flow, `docs/03` § Downgrade flow, `docs/05` § Effective private, § Privacy Flip Worker and § Deletion Requests, `docs/06` § Account Deletion, `docs/07` § Privacy Flip Monitor, `docs/04` and `dev/docs/backup-restore.md` (the deletion log and the restore), `docs/08` (the write rule and the 72-hour lifecycle), and the privacy-flag write rule in `openspec/project.md`.
- **Performance:** the rule gains one check on a row the queries already read; plans are in `design.md` D6.
