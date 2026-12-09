## Context

The appeal loop has three parts:

- **User side** (`content-moderation-appeal`): `POST/GET /api/v1/appeals` in the ban-exempt realm.
- **Admin side** (`admin-appeal-review`): `/admin/appeals` with approve and reject.
- **Sign-in** (`auth-signin`): the 403 that mints the `scope=appeal` token.

Before this change, nothing on `users` recorded *which* moderation action is live: only `is_banned` and `suspended_until`. So:

- an approve could not tell whether the appeal belonged to the live action;
- the own-status read could not tell an old same-type decision from a current one;
- the queue could not show where a ban came from.

Issue #632 lists the four cases. The operator decided items 1 and 2 on 2026-12-06 (comment on #632). Items 3 and 4 needed no decision.

**Ban/suspend write paths.** These are all the writers today, from a grep of `is_banned = TRUE` writes in main code:

| Path | Code |
|---|---|
| Admin suspend, and report-queue `suspend_author_7d` | `UserModerationRepository.applySuspendUserUpdate` (shared) |
| Admin permanent ban, and report-queue `ban_author` | `BanPrimitives.applyPermanentBan` (shared) |
| CSAM takedown | `CsamRepository.banUploaderPermanently` |

The issue also names "auto-moderation paths". None exist: auto-moderation only hides content (`post_auto_hidden`), and docs/02 § Moderation lists suspend and ban as manual. So the three primitives above are every writer.

**Item 3 is unreachable today.** The only writer of `users.deleted_at` is the hard-delete tombstone (`AccountHardDeleteWorker.SQL_TOMBSTONE`). It nulls `google_id_hash` and `apple_id_hash` in the same `UPDATE`, so a tombstoned account already gets 404 at sign-in. The fix is defence in depth for any future soft-delete writer that keeps the hashes.

**Found while reading.** The CSAM takedown's idempotency guard is `WHERE is_banned = FALSE`. A *suspended* uploader matches nothing, stays suspended, and the 7-day `suspension-unban-worker` then lifts the ban. The operator's decision text treats the CSAM handler as an escalation path (suspend → permanent), so this change fixes the guard (D6).

## Goals / Non-Goals

**Goals:**
- An approve never lifts an action the appeal was not filed against.
- Escalating the action closes the stale pending appeal, so the user can appeal the live action and the mobile form shows again.
- A CSAM-origin ban stays appealable, its appeal is labelled in the queue, and only `owner` may approve it.
- A soft-deleted account at sign-in gets no appeal token.
- The own-status read scopes a decided appeal to the live action by its start time, with no `suspended_until − 7 days` heuristic.

**Non-Goals:**
- A `moderation_actions` history table with appeals foreign-keyed to it. That is cleaner in theory, but it is a redesign, and two columns on `users` give the same guarantee for the live action.
- Variable suspension lengths. The fixed 7 days stays.
- Any mobile code change. D7 keeps the wire shape.
- A notification when an appeal is superseded. The ban that supersedes it already writes its own `account_action_applied` notification.

## Decisions

### D1: `users.banned_at` + `users.ban_origin` record the live action (V42)

`banned_at TIMESTAMPTZ NULL` holds the start of the live action. `ban_origin TEXT NULL CHECK (ban_origin IN ('admin','csam'))` holds its source.

- **Who writes them.** Every ban/suspend primitive sets both in its existing `UPDATE` (D3). An unban does not clear them: they are only read while `is_banned`, and the next action overwrites them.
- **No coupling CHECK.** A rule like `NOT is_banned OR banned_at IS NOT NULL` is left out. It would break every test and smoke fixture that seeds `is_banned = TRUE` directly (17 backend test files), and pre-V42 banned rows have no reliable start time. A NULL `banned_at` therefore means "start unknown". Every reader treats NULL conservatively, that is, the way the code behaved before this change (D4, D7).
- **No `banned_at` backfill.** The only source is `admin_actions_log`, and it is incomplete for this purpose: report-queue rows target the queue item, and CSAM re-triggers log again. An approximate start time is exactly the heuristic the operator ruled out.
- **`ban_origin` backfill.** `'csam'` is stamped on banned users that have a `csam_takedown` audit row. That direction is the safe one, because it gates more strictly. The same statement clears `suspended_until`: a pre-V42 takedown skipped an already-suspended uploader, so without this the unban worker would lift a CSAM match after 7 days, and an admin suspend or ban could re-stamp it `'admin'`. Ceiling: a user whose CSAM ban an owner lifted and who was later suspended for something else would be escalated too. Production is not live and staging data is synthetic, so no real account is affected.
- **Not on `visible_users`.** The view is deliberately not recreated: moderation columns stay off the user-visibility view, and no reader needs them there.

### D2: A new `appeals.status = 'superseded'`, not `rejected`

A superseded appeal was never decided. Marking it `rejected` would:
- tell a later-unbanned user, through the own-status read, that a human rejected them;
- and would call for an `appeal_decided` notification.

So V42 swaps the inline `appeals_status_check` in place (the V40 precedent) to add `'superseded'`.

- `reviewed_at` is set to the close time, and `reviewed_by` stays NULL (system).
- The value never leaves the backend: the own-status read never returns it (D7), and the admin queue lists `pending` only.
- The partial indexes (`WHERE status = 'pending'`) are unchanged.

### D3: Every new action supersedes the pending appeal in the same transaction

There is one helper, `BanPrimitives.supersedePendingAppeals(conn, userId)`:

```sql
UPDATE appeals SET status = 'superseded', reviewed_at = NOW()
 WHERE user_id = ? AND status = 'pending'
```

It runs on the caller's connection, after that caller's `users` `UPDATE`. The three primitives call it:

- `applySuspendUserUpdate`: a new suspension, or a re-suspension, which resets the clock and is a new admin action with its own audit row;
- `applyPermanentBan`: a new ban, or an escalation from a suspension;
- the CSAM takedown, when it applies (D6).

The no-op paths keep their existing early returns and supersede nothing: already-banned, rejected suspension, and a CSAM re-trigger.

The helper lives in `BanPrimitives` because it is part of "start a moderation action", the object both admin entry points already share. The CSAM repository already sits beside admin code (it writes through `AdminAuditLogger`), so calling the same `internal` helper adds no new dependency direction.

**Lock order.** Every ban path locks the `users` row first (`FOR UPDATE`, or the `UPDATE` itself), then writes `appeals`. D4 makes approve follow the same order, so the two cannot deadlock.

### D4: Approve checks the live action under a user→appeal lock

The new sequence is:

1. Read the appeal's `user_id`, without a lock.
2. Lock the user: `SELECT is_banned, suspended_until, banned_at, ban_origin FROM users WHERE id = ? FOR NO KEY UPDATE` (serializes against ban/unban writes without blocking the user's own foreign-key inserts).
3. Lock the appeal: `SELECT status, action_type, created_at FROM appeals WHERE id = ? FOR UPDATE`.
4. If the appeal is not `pending`, return `NoOpAlreadyResolved`, as today.
5. If the user is banned and the live action does not match the appeal, supersede the appeal (D3 helper) and return `Superseded`. No lift, no audit row, no notification. A mismatch means either:
   - `action_type` differs from the live type (`suspended_until IS NULL → permanent_ban`), or
   - `banned_at` is non-NULL and later than the appeal's `created_at`.
6. If the user is banned with `ban_origin = 'csam'` and the acting role is not `owner`, return `ForbiddenCsamOrigin` and roll back (D5).
7. Otherwise, the existing approve: lift, `appeal_approved` audit row, notification.

**Not banned.** If the user is not banned (the unban worker or an admin already lifted the action), the shipped "approve after the unban worker" behaviour is unchanged: the transition happens and the lift is a no-op.

**Why `Superseded` writes no audit row.** It records no human decision. The appeal row itself records the close (`superseded`, `reviewed_at`), and the action that made the appeal stale has its own audit row.

**When `Superseded` can happen.** After V42 it is reachable only through two cases:
- the submit-vs-ban race (see Risks);
- a legacy pending appeal the V42 data fix did not cover. The fix only supersedes legacy type mismatches; NULL-`banned_at` rows keep today's behaviour.

The route still 303s back to the queue, where the appeal is gone.

### D5: CSAM origin is shown, and lifting a CSAM-origin ban is owner-only

**Queue.** `listPending` joins `users` (admin module, lint-exempt) and projects `csam_origin = (u.is_banned AND u.ban_origin = 'csam')`. `appeals.peb`:
- renders a `st err` "CSAM" chip next to `action_type`;
- for any role other than `owner` (`adminRole`, already in the shell model), replaces the approve form with the hint "Owner approval required (CSAM-origin ban)".

**Server-side enforcement.** The check runs inside the approve transaction against the locked user row (D4 step 6). It is the same in-transaction role check `unban` already does for `moderator` on permanent bans, so it is not a new pattern. The route maps `ForbiddenCsamOrigin` to 403. `reject` stays available to owner/admin: rejecting keeps the ban.

**Manual unban.** `UserModerationRepository.unban` gets the same owner-only rule for `ban_origin = 'csam'`, returning a new `UnbanOutcome.ForbiddenCsamOrigin` (403 plus a message). Without it, an `admin` could not approve the CSAM appeal but could lift the same ban one click away on `/admin/users`, and the operator's owner-only rule would be cosmetic. This is the one place the change goes beyond the literal decision text. It narrows rather than widens access; the operator approved it as a corollary of decision 2 on 2026-12-10.

### D6: The CSAM takedown escalates and stamps its origin

`banUploaderPermanently` now:
- reads the uploader's prior state under lock: `SELECT is_banned, suspended_until, ban_origin … FOR NO KEY UPDATE`, annotated `@AllowMissingBlockJoin`, following the `ReferralGrantRepository` ban-status read precedent;
- applies the ban unless the uploader is already a CSAM-origin permanent ban.

| Prior state | Result |
|---|---|
| Not banned | New permanent ban |
| Suspended | Escalated to a permanent ban (the bug fix) |
| Admin-origin permanent ban | Stamped `ban_origin = 'csam'` with a new `banned_at`, as a new action: its appeal now needs the owner, so the pending admin-ban appeal is superseded |
| CSAM-origin permanent ban | No-op (the spec'd idempotent re-trigger) |

**Applied write.** One `UPDATE` sets `is_banned = TRUE`, `suspended_until = NULL`, `banned_at = NOW()`, `ban_origin = 'csam'`, `token_version + 1`. Then `supersedePendingAppeals` runs.

**Audit row.** The `csam_takedown` `before_state` now carries the true prior `is_banned` and `suspended_until`. Before, it inferred `is_banned` from "newly banned", which a suspended prior state would make false.

### D7: The own-status read scopes by `banned_at` and hides `superseded`

`AppealService.latestStatus`:

- A `superseded` latest appeal is never returned, banned or not. The read returns the no-appeal result, so the mobile `has_appeal = false` → form path shows the form.
- While banned, a decided appeal is stale when any of these holds:
  - it is `approved`;
  - its `action_type` differs from the live type;
  - `banned_at` is non-NULL and later than the appeal's `created_at`.

  The first two are the shipped D5 rules from #630. They stay because they are provable even when `banned_at` is NULL. The third closes the same-type case.
- A `pending` appeal is still always returned. After D3 a pending appeal belongs to the live action, apart from the race in Risks.

`UserRow` gains `bannedAt: Instant? = null`, selected by `JdbcUserRepository`. The default keeps every construction site compiling.

### D8: Sign-in answers a soft-deleted account like an unknown identity

`POST /api/v1/auth/signin` checks `user.deletedAt != null` right after the provider-hash lookup, before the ban branch. It responds 404 `user_not_found`, exactly like a missing row: no appeal token, no token pair, no `login_events` row.

| Alternative | Why not |
|---|---|
| 404 `user_not_found` (chosen) | It is what a real tombstoned account already gets, because the hashes are nulled. It is the existing `auth-signin` contract for "no account for this identity", and the client's existing handling routes to signup. |
| 401 `token_revoked` | Describes a token, and a sign-in carries none. |
| 403 `account_banned` without a token | Breaks the "403 always carries an appeal token" contract. |

The check also fixes the non-banned soft-deleted case, which today gets a token pair that every authenticated route then 401s.

Known ceiling: if a soft-deleted row ever kept its provider hash, the client would route the 404 to signup, and signup would answer 409 `user_exists` for the same hash: a loop. No writer produces that row today (`deleted_at` is set only by the tombstone, which nulls the hashes), so signup is left unchanged. A future writer that soft-deletes without nulling the hashes must also make signup treat the deleted row as absent.

## Standards conformance (docs/11)

- **§3.1 Layering:** routes stay thin and map outcomes to HTTP. Rules live in `AppealService` and the admin repositories' transactions, and SQL lives in the repositories. No new route, service or repository.
- **§3.2 JDBC:** every changed write path is still one transaction on one connection. D4 adds a consistent lock order.
- **Pattern Registry:**
  - The owner-only gate reuses the in-transaction role-check pattern (`unban` and the moderator check).
  - The status widening reuses the V40 in-place CHECK swap.
  - The shared ban helper extends `BanPrimitives`, the existing "one ban behavior" seam.
  - No second pattern, so no docs/11 amendment.
- **§3.6 Admin UI:** the CSAM chip reuses the shipped `.st.err` status chip from frame 23's own idiom. Admin mockup frame 23 gains a CSAM example card so the board keeps showing the full target surface.

## Cross-layer scope (docs/12)

| Layer | State |
|---|---|
| Backend | This change: V42, the ban-path stamping and supersede, the approve guard, the CSAM escalation, the own-status scoping, the sign-in deleted check. |
| Admin | This change: the CSAM origin chip, owner-only approve (403 + hidden control), owner-only unban of CSAM-origin bans. |
| Mobile | No code change. The existing `has_appeal = false` → form path is reused after a supersede, verified by a backend route test and local E2E. |

No layer is deferred.

## Risks / Trade-offs

- **Submit-vs-ban race.** An appeal submission is not serialized against a concurrent ban. If the ban's supersede runs before the appeal commits, that appeal stays pending. The approve guard catches the escalation case by `action_type` (D4). In a same-type race (a re-suspension committing while a suspension appeal is being filed), approving lifts the new suspension. That is low-harm, and the window is milliseconds. `ponytail:` comment in `AppealService.submit`. The upgrade is to lock the `users` row inside the appeal insert.
- **A re-suspension supersedes a pending suspension appeal.** The user must file again, and the 5-per-day cap applies. This is consistent with "an appeal belongs to one action".
- **The owner-only unban is a policy extension (D5).** It is narrowing and easy to revert (one guard). It is flagged in the PR.
- **Legacy rows with NULL `banned_at`.** These are staging synthetic data only; production is not live. They keep #630's behaviour for the same-type case until their next action stamps them.

## Migration Plan

`V42__moderation_action_start_and_appeal_supersede.sql` (re-verify V42 is free against `origin/main` and the open PRs before merge):

1. Add both `users` columns.
2. Swap `appeals_status_check` in place.
3. Backfill `ban_origin = 'csam'` and escalate a still-suspended CSAM uploader to permanent.
4. Supersede legacy pending appeals whose `action_type` mismatches the live action.

Every statement is additive or a data fix. Rollback is a revert of the code; the columns are unused without it. The appeals CHECK must stay wide while any `superseded` rows exist.

## Open Questions

None. Items 1 and 2 are decided on #632. D5's unban extension was approved by the operator on 2026-12-10.
