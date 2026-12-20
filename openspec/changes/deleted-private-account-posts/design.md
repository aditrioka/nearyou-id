## Context

"Effectively private" is computed at read time from three columns of `users`: `private_profile_opt_in`, `subscription_status` and `privacy_flip_scheduled_at`. Deleting an account (the tombstone) keeps all three and removes the follows. Subscription events still update the deleted row and the 72-hour window still runs out, so the answer can change from private to public after the person is gone. `private-profile-timeline-gate` D5 recorded this as a known limit. On 2026-12-18 the operator chose option A of [#718](https://github.com/aditrioka/nearyou-id/issues/718): remember at deletion that the account was private, and keep its posts hidden for good.

## Goals / Non-Goals

**Goals**

- Once a private account is deleted, no list ever shows its posts again.
- One rule in one place. No read gets its own copy.
- The Nearby and Global plans stay as they are.

**Non-Goals**

- Reads by a post id (post detail, its replies, edits and likes, chat cards). The operator kept these open in #716.
- Posts of a deleted account that was public. They stay in the feeds as "Akun Dihapus".
- How the radius filter of Nearby is written ([#717](https://github.com/aditrioka/nearyou-id/issues/717)).

## Cross-layer scope

| Layer | Change |
|---|---|
| Backend | The shared rule, the deletion worker and the writers listed in D3 |
| Mobile | None. The restore warning is the existing `privacy_flip_warning` notification, which the app already renders with its date |
| Admin | Resolving a deleted account's overdue row keeps the opt-in (D3). No new screen or control |

No layer is deferred.

## Decisions

### D1. Reuse `private_profile_opt_in` as the stored outcome

The worker sets two columns in the tombstone `UPDATE`:

```sql
private_profile_opt_in    = <effectivePrivateSql("u")>,
privacy_flip_scheduled_at = NULL
```

The shared rule then stops asking for a subscription once the account is deleted:

```sql
(u.private_profile_opt_in AND (u.subscription_status IN ('premium_active', 'premium_billing_retry') OR u.deleted_at IS NOT NULL))
OR (u.privacy_flip_scheduled_at IS NOT NULL AND u.privacy_flip_scheduled_at > now())
```

| Option | For | Against |
|---|---|---|
| **Reuse the column (chosen)** | No migration. Covers accounts deleted before this change. The column keeps its meaning: this person's posts are private | It has other writers, so each must leave deleted rows alone (D3) |
| New column `users.deleted_while_private` | Only the worker writes it | Migration, a re-created `visible_users` view, a backfill for accounts already deleted, and a staging deploy step, for the same result |
| Freeze the existing columns and leave the rule alone, for example `privacy_flip_scheduled_at = 'infinity'` | No change to the rule | The next `RENEWAL` event clears that column, and it fills the admin's flip monitor with rows that are not flips |
| Stop subscription events for deleted accounts | Small | The 72-hour window still runs out by itself |

The worker stores the outcome, not the raw opt-in, because a Free account can hold an old opt-in that never took effect. Such an account is public, and its posts must behave like any other public account's.

### D2. Which reads can show a deleted author's post

All of them use the fragment or drop deleted authors, so the rule changes in one place.

| Read | Today for a deleted private author | After |
|---|---|---|
| Nearby, Global | Hidden until the Premium and its window end | Hidden for good |
| The viewer's liked list | Same as Nearby and Global | Hidden for good |
| Guest feed | Never: it joins `visible_users`, which has no deleted accounts | Unchanged |
| Search (posts and usernames) | Never, same reason | Unchanged |
| Profile and its post list | `404` | Unchanged |
| Following | Never: the follows are deleted with the account | Unchanged |
| Post detail and everything read by a post id, chat cards | Open | Open (operator decision, #716) |

A deleted account cannot gain a follower, because following it answers `404`. One race was open: a follow that passed this check just before the deletion could be saved just after it, and that follower would keep seeing the posts. The follow transaction now locks the rows of both accounts and checks `deleted_at` again, so either the follow is refused or the deletion removes it. The follower's row is included because a deleted follower would otherwise stay in the target's follower count.

### D3. Nobody else changes the outcome

| Writer of the two columns | On a deleted account |
|---|---|
| `PrivacyFlipWorker` | Already skips it (`deleted_at IS NULL`) |
| Subscription events | `EXPIRATION` no longer schedules a flip, so no flip warning is written either. Status changes are still stored and no longer matter |
| Admin resolve of an overdue flip | Clears the schedule and keeps the opt-in. Only an account deleted before this change can still have such a row |
| Deletion request and restore (D4, the window only) | They change a window only while it is running, and a deleted account has none. A request or restore that waits for the worker finds the window cleared |
| Settings (`PATCH /api/v1/user/private-profile`) | The route already rejects a deleted account. The `UPDATE` gains `deleted_at IS NULL`, so a request that races the worker cannot undo it, the same guard `PATCH /api/v1/user/profile` has |

A source test lists the files that may write `private_profile_opt_in`, so a new writer fails the build until somebody checks this table.

### D4. The 72-hour window does not run out while a deletion is pending

A weekly or monthly plan ends inside the 30-day waiting period once it is cancelled. Without this decision such an account becomes public 72 hours later, with the person's name on the posts, and stays public after the deletion. D1 would then protect little more than yearly subscribers.

While a deletion is pending, the window ends 30 days after the planned deletion instead of 72 hours after the Premium:

- **The Premium ends during the wait:** the webhook schedules the flip as before and then extends it.
- **The deletion is requested inside a running window:** the request extends it. This holds for every source, including the Apple events.
- **The person restores the account:** if no other request is pending, a window longer than 72 hours is cut to 72 hours from now, and a `privacy_flip_warning` with the new date is sent. They get the usual notice, not a profile that is suddenly public.
- **The person turns the private profile off, or renews:** as today. Both clear the window. The app offers the switch only to Premium callers, so someone whose Premium ended has to restore the account to have their posts public again. That is the same limit the 72-hour window has today.

One state needs more than an extension. A `BILLING_ISSUE` that arrives after the `EXPIRATION` leaves an account that reads as premium with a window in the past (#606), and the next `EXPIRATION` would keep that date and make the profile public at once. The profile was private until that event, so the webhook now starts a fresh 72 hours, with or without a pending deletion.

While a deletion is pending the `EXPIRATION` event sends no flip warning, because its date would be wrong. The `subscription_expired` notification is unchanged.

**Why extend the date and not add a condition to the rule:** the rule reads only the `users` row. A lookup in `deletion_requests` would add a subquery to every read, which is what made an earlier version of Nearby slow (`private-profile-timeline-gate` D3). **Why 30 days after the deletion date:** the worker runs daily and retries a failed row on the next run, so the window must outlast several failed runs.

**Order of locks.** A request and a restore first write their own row (`deletion_requests`), then lock the `users` row **by id alone**, and test the window only in the statement after that. The lock is therefore taken even when there is no window yet. An update with the condition in its `WHERE` would match no row, wait for nobody, and miss an `EXPIRATION` that runs at the same time. The worker takes the two rows in the same order. The webhook writes the `users` row first and reads the pending request in a second statement, so whichever of the two commits last sees the other.

**Cost.** A private profile can outlast its Premium for as long as a deletion is pending, with no overall limit. The operator accepted this on 2026-12-18 (option A, without a guard).

### D5. Accounts that were deleted before this change

Nothing is migrated. From the deploy on, a deleted account whose stored opt-in is still on counts as private. That covers every account that was private when it was deleted, unless an admin resolved its flip. It also covers a deleted Free account with an old opt-in that had no effect. For that small group the posts disappear from the feeds although the account was public; the database can no longer tell the two apart, and hiding is the safe side. Production has no accounts yet, and staging holds synthetic data only. For the same reason, a request that is already pending at the deploy with a running window is not extended (D4).

### D6. Plans

Measured on PostgreSQL 16 + PostGIS 3.4 with 5,000 users and 200,000 posts, 100,000 of them within 20 km of the viewer. Every fifth account is deleted, and the deleted private ones have no Premium any more. Median of seven runs in ms, first page. The plan is the same before and after in every row.

| Read | 10 % private: before | after | 90 % private: before | after |
|---|---|---|---|---|
| Nearby 20 km | 284 | 277 | 223 | 198 |
| Nearby 1 km | 2.8 | 3.2 | 2.9 | 3.5 |
| Global | 0.4 | 0.4 | 0.8 | 1.2 |
| Guest feed | 0.2 | 0.2 | 0.3 | 0.4 |

The added check reads a column of a row the query already has. At 90 % private, Global reads a little further because it now skips the deleted private authors too.

### D7. Restoring a backup

`dev/backup/reconcile.sql` repeats the worker's tombstone on a restored database, so it sets the same two columns. The restored row cannot answer the question: the backup is up to a week older than the deletion, and the person may have turned private, or lost their Premium, in between. The worker therefore writes the recorded outcome into its off-site deletion log (`private`), and the script takes it from there. This also keeps the rule in one place; the script has no copy of the formula.

An entry without the value counts as private. Such entries exist on staging only. The worker repeats the last 30 days of its log on every run, so after the deploy these entries get a second copy with the value, and the script prefers that copy.

With D4 the script has one more step. It already starts the 30 days of every pending request again, so a window that was extended to the old deletion date could now end before the new one. The script therefore moves the window of these accounts to 30 days after the new date. It does so even when the window looks over: a restored database cannot tell whether the flip had already run, and private is the safe side.

## Standards conformance

Follows `docs/11` § Pattern Registry without a new pattern: one shared SQL fragment, the SQL in the repositories, and a notification written in the transaction that causes it and sent after the commit (as `SubscriptionService` does). No divergence to declare.

## Risks / Trade-offs

- [The meaning of `private_profile_opt_in` on a deleted row differs from a live one] → Documented at the fragment, in `docs/05` and in `private-profile`. Outside the rule, only the settings read of a live account, the admin user view and the admin flip monitor show the raw column.
- [A new writer of the column forgets deleted accounts] → The source test in D3.
- [The admin flip monitor shows a window that ends weeks from now] → Correct: the deletion comes first. `docs/07` says so.
- [A long outage of the deletion worker] → The window outlasts the planned date by 30 days. A worker that fails for a month is an incident of its own.

## Migration Plan

No migration, secret or flag. The rule applies from the first request after the deploy. A rollback restores the old rule; accounts deleted in between keep their recorded outcome and would follow the old formula again.

## Open Questions

None. The operator decided D4 on 2026-12-18.
