# content-moderation-appeal Specification

## Purpose
The user-facing recourse for account-level moderation actions (7-day suspension / permanent ban): the `appeals` ledger (data model + `pending → approved | rejected` lifecycle) and the ban-exempt submission endpoint (eligibility = `is_banned`, shadow-ban exclusion, one-pending guard, per-user daily rate-limit, 1000-char length guard, server-derived `action_type`) plus the own-appeal-status read and a proactive in-app `appeal_decided` notification on each decision (in-app only, no FCM) — so an actioned user can contest a mistake and learn the outcome.
## Requirements
### Requirement: Appeals ledger schema

The system SHALL persist moderation appeals in an `appeals` table created by Flyway migration `V34__appeals.sql` (the version number MUST be re-verified as the next-free version at pre-merge). The table MUST have these columns:
- `id` UUID PK;
- `user_id` UUID NOT NULL `REFERENCES users(id) ON DELETE CASCADE`;
- `action_type` TEXT NOT NULL `CHECK (action_type IN ('suspension','permanent_ban'))`;
- `appeal_text` TEXT NOT NULL `CHECK (char_length(appeal_text) BETWEEN 1 AND 1000)`;
- `status` TEXT NOT NULL DEFAULT `'pending'` `CHECK (status IN ('pending','approved','rejected'))`;
- `decision_reason` TEXT (nullable, `CHECK` length ≤ 1000);
- `reviewed_by` UUID `REFERENCES admin_users(id) ON DELETE SET NULL`;
- `reviewed_at` TIMESTAMPTZ (nullable);
- `created_at` TIMESTAMPTZ NOT NULL DEFAULT NOW().

The migration MUST also create a partial-unique index `appeals_one_pending_per_user ON appeals(user_id) WHERE status = 'pending'` and a partial index `appeals_pending_created_idx ON appeals(created_at) WHERE status = 'pending'`. No partial-index predicate may reference `NOW()`.

Migration `V42__moderation_action_start_and_appeal_supersede.sql` SHALL widen the `status` CHECK in place to `CHECK (status IN ('pending','approved','rejected','superseded'))`: drop `appeals_status_check`, then re-add it under the same name. `superseded` marks an appeal closed by a newer moderation action, not by a reviewer (see "A new moderation action supersedes the pending appeal"). The partial indexes are unchanged.

#### Scenario: Valid appeal row persists
- **WHEN** an appeal row is inserted with `action_type = 'suspension'`, a 1–1000-char `appeal_text`, and `status = 'pending'`
- **THEN** the insert succeeds and `created_at` is populated by the DB default

#### Scenario: Over-length appeal text rejected at the schema
- **WHEN** an appeal row is inserted with `appeal_text` longer than 1000 characters
- **THEN** the DB `CHECK` constraint rejects the insert

#### Scenario: Admin deletion does not destroy appeal history
- **WHEN** the `admin_users` row referenced by an appeal's `reviewed_by` is deleted
- **THEN** the appeal row survives with `reviewed_by` set to NULL (the audit/appeal record is retained)

#### Scenario: The superseded status is accepted and unknown statuses are rejected
- **WHEN** an appeal's `status` is set to `'superseded'`
- **THEN** the update succeeds
- **AND** setting `status` to any value outside the four listed is rejected by the `appeals_status_check` constraint

### Requirement: Ban-exempt appeal submission endpoint

The backend SHALL expose `POST /api/v1/appeals` mounted under the ban-exempt authenticated realm (per the `auth-jwt` modification) so that an `is_banned` subject — who is 403'd on every standard authenticated route — can submit. The endpoint MUST still validate the JWT's `token_version` (a `token_version` mismatch returns HTTP 401 `token_revoked`, unchanged). The request body carries `appeal_text` only; on success the endpoint returns HTTP 201 with the created appeal's id and `status = 'pending'`. `appeal_text` passes the shared `ContentLengthGuard` (`appeal.text` = 1000 code points) before any DB work: text with no visible character (empty, whitespace-only, or only invisible characters per the guard rule in `backend-bootstrap`) is rejected HTTP 400 `content_empty` whatever its length, and text with a visible character over the limit HTTP 400 `content_too_long`.

#### Scenario: Suspended user submits an appeal
- **GIVEN** caller A has `is_banned = TRUE` and `suspended_until > NOW()` and presents a JWT whose `token_version` matches `users.token_version`
- **WHEN** A `POST`s `/api/v1/appeals` with a valid `appeal_text` and no pending appeal exists
- **THEN** the response is HTTP 201, a `pending` appeal row is created, and `action_type = 'suspension'`

#### Scenario: Permanently-banned user submits an appeal
- **GIVEN** caller B has `is_banned = TRUE` and `suspended_until IS NULL` and a matching `token_version`
- **WHEN** B `POST`s `/api/v1/appeals` with a valid `appeal_text` and no pending appeal exists
- **THEN** the response is HTTP 201 and the persisted row has `action_type = 'permanent_ban'`

#### Scenario: Appeal text with no visible character is rejected
- **GIVEN** caller A is eligible to appeal
- **WHEN** A `POST`s `/api/v1/appeals` with `appeal_text` `"\u200B\u2060 \u3164\u200D"`
- **THEN** the response is HTTP 400 `content_empty` and no appeal row is created

#### Scenario: Revoked token rejected at the ban-exempt realm
- **WHEN** a request to `POST /api/v1/appeals` arrives with a JWT whose `token_version` is older than `users.token_version`
- **THEN** the response is HTTP 401 `token_revoked` (the ban-exempt realm relaxes the ban check, NOT the revocation check)

### Requirement: Appeal eligibility is is_banned and never reveals shadow-ban

The submission endpoint SHALL accept an appeal only when the subject has `is_banned = TRUE`. Any caller with `is_banned = FALSE` MUST receive an identical HTTP 409 `no_actionable_moderation` response — whether the caller is a normal user or a shadow-banned-only user (`is_shadow_banned = TRUE`, `is_banned = FALSE`). The response MUST NOT distinguish the two states in body, headers, or timing-sensitive branching, preserving shadow-ban invisibility.

#### Scenario: Normal (un-actioned) user cannot appeal
- **GIVEN** caller C has `is_banned = FALSE` and `is_shadow_banned = FALSE`
- **WHEN** C `POST`s `/api/v1/appeals`
- **THEN** the response is HTTP 409 `no_actionable_moderation` and no appeal row is created

#### Scenario: Shadow-banned-only user gets the identical no-op response (no state leak)
- **GIVEN** caller D has `is_shadow_banned = TRUE` and `is_banned = FALSE`
- **WHEN** D `POST`s `/api/v1/appeals`
- **THEN** the response is the SAME HTTP 409 `no_actionable_moderation` envelope returned to caller C, with nothing that could confirm the shadow-ban state

### Requirement: One pending appeal per user

The system SHALL permit at most one `pending` appeal per user. A submission while the user already has a `pending` appeal MUST return HTTP 409 `appeal_already_pending`. Once the pending appeal is decided (`approved` or `rejected`) or `superseded` by a new moderation action, a new submission is permitted.

#### Scenario: Second concurrent submission rejected
- **GIVEN** caller A already has a `pending` appeal
- **WHEN** A `POST`s `/api/v1/appeals` again
- **THEN** the response is HTTP 409 `appeal_already_pending` and no second row is created

#### Scenario: New appeal allowed after a decision
- **GIVEN** caller A's previous appeal has `status = 'rejected'` and A is still `is_banned = TRUE`
- **WHEN** A `POST`s `/api/v1/appeals`
- **THEN** the response is HTTP 201 and a new `pending` appeal row is created

#### Scenario: Concurrent submissions race the one-pending guard
- **GIVEN** caller A has no pending appeal and issues two submissions that race past the application-level pre-check
- **WHEN** both reach the `appeals_one_pending_per_user` partial-unique index
- **THEN** exactly one succeeds with HTTP 201 and the other is mapped to HTTP 409 `appeal_already_pending` (the unique-violation is caught and translated, never surfaced as a 5xx)

#### Scenario: New appeal allowed after a supersede
- **GIVEN** caller A's pending `suspension` appeal was `superseded` when A's suspension was escalated to a permanent ban
- **WHEN** A `POST`s `/api/v1/appeals`
- **THEN** the response is HTTP 201 and a new `pending` appeal row is created with `action_type = 'permanent_ban'`

### Requirement: Submission rate limit

The submission endpoint SHALL rate-limit per user via the canonical Redis hash-tag key shape `{scope:rate_appeal_day}:{user:<user_id>}` (the shipped `{scope:rate_*_day}:{user:…}` two-segment family required by `RedisHashTagRule`; `_day` = fixed-window marker) using the shared `computeTTLToNextReset` helper (no hardcoded reset math). Exceeding the daily cap MUST return HTTP 429 with the time-to-reset surfaced.

#### Scenario: Daily submission cap enforced
- **GIVEN** caller A has reached the daily appeal-submission cap
- **WHEN** A `POST`s `/api/v1/appeals` again within the window
- **THEN** the response is HTTP 429 and conveys the time until the limit resets

### Requirement: Server-derived action_type

The `action_type` recorded on an appeal SHALL be derived server-side from the subject's `users` row (`suspended_until IS NULL → 'permanent_ban'`, otherwise `'suspension'`). Any client-supplied `action_type` MUST be ignored.

#### Scenario: Client cannot spoof action_type
- **GIVEN** caller A is suspended (`suspended_until > NOW()`) and includes `action_type = 'permanent_ban'` in the request body
- **WHEN** A submits the appeal
- **THEN** the persisted row has `action_type = 'suspension'` (server-derived), not the client value

### Requirement: Own-appeal-status read

The backend SHALL expose an authenticated read (under the ban-exempt realm) returning the caller's most-recent appeal `status` (`pending` / `approved` / `rejected`), `action_type`, `created_at`, `reviewed_at`, and `decision_reason` when present. When the caller has never submitted an appeal, the endpoint MUST return an empty/no-appeal result rather than an error.

A `superseded` appeal MUST never be returned, whether or not the caller is banned. When the most-recent appeal is `superseded`, the read MUST return the no-appeal result. A superseded appeal was never decided by a reviewer, and the user may appeal the live action.

The read MUST scope to the caller's CURRENT moderation action. While the caller is `is_banned`, a decided appeal that belongs to an EARLIER action MUST be treated as no appeal (the no-appeal result), so a re-banned user reaches the submission form instead of a stale read-only decision. A decided appeal belongs to an earlier action when any of these holds:
- it is `approved` (an approval lifts the ban, so any live ban is a newer action);
- its `action_type` differs from the live action's server-derived `action_type` (an escalation);
- the caller's `users.banned_at` is non-NULL and later than the appeal's `created_at` (the appeal was filed before the live action started; this covers a same-type re-ban).

When `banned_at` is NULL (start unknown), only the first two rules apply. A `pending` appeal is always returned.

A caller who is not banned reads their most-recent appeal (the no-appeal result when it is `superseded`; the read never falls back to an older appeal), so an appellant whose ban an approval lifted still reads the `approved` decision with a normal access token.

#### Scenario: Pending appeal status returned
- **GIVEN** caller A has a `pending` appeal
- **WHEN** A reads their appeal status
- **THEN** the response reports `status = 'pending'` with the submission `created_at`

#### Scenario: Decided appeal status with reason returned
- **GIVEN** caller A's latest appeal is `rejected` with a `decision_reason`
- **WHEN** A reads their appeal status
- **THEN** the response reports `status = 'rejected'`, the `decision_reason`, and `reviewed_at`

#### Scenario: No appeal yet returns a no-appeal result
- **GIVEN** caller E has never submitted an appeal
- **WHEN** E reads their appeal status
- **THEN** the response is a successful empty/no-appeal result (not a 4xx error)

#### Scenario: An approved appeal from an earlier ban is not returned to a re-banned caller
- **GIVEN** caller F's latest appeal is `approved` and F is banned again (`is_banned = TRUE`), with the same action type as the approved appeal
- **WHEN** F reads their appeal status
- **THEN** the response is the empty/no-appeal result
- **AND** F can submit a new appeal for the live action

#### Scenario: A rejected suspension appeal is not returned after an escalation to a permanent ban
- **GIVEN** caller G's latest appeal is a `rejected` appeal with `action_type = 'suspension'`
- **AND** G is now permanently banned (`is_banned = TRUE`, `suspended_until IS NULL`)
- **WHEN** G reads their appeal status
- **THEN** the response is the empty/no-appeal result

#### Scenario: A pending appeal is returned even when the live action changed
- **GIVEN** caller J has a `pending` appeal with `action_type = 'suspension'` that the escalation did not supersede (the submission committed concurrently with the ban, after the ban's supersede ran)
- **AND** J is now permanently banned
- **WHEN** J reads their appeal status
- **THEN** the response reports `status = 'pending'` and `action_type = 'suspension'`
- **AND** approving it supersedes it instead of lifting the permanent ban (see `admin-appeal-review`)

#### Scenario: A superseded appeal is never returned
- **GIVEN** caller J's latest appeal is `superseded` (J's suspension was escalated to a permanent ban while the appeal was pending)
- **WHEN** J reads their appeal status, while banned or after an unban
- **THEN** the response is the empty/no-appeal result

#### Scenario: A rejected appeal for the live action is still returned
- **GIVEN** caller H is permanently banned with `banned_at = T1`
- **AND** H's latest appeal is a `rejected` appeal with `action_type = 'permanent_ban'` and `created_at` after T1
- **WHEN** H reads their appeal status
- **THEN** the response reports `status = 'rejected'` and `action_type = 'permanent_ban'`

#### Scenario: A same-type rejection from an earlier suspension is not returned after a re-suspension
- **GIVEN** caller K's suspension appeal was `rejected`, the suspension lapsed, and K was suspended again with `banned_at` later than that appeal's `created_at`
- **WHEN** K reads their appeal status
- **THEN** the response is the empty/no-appeal result
- **AND** K can submit a new appeal

#### Scenario: A same-type rejection from an earlier permanent ban is not returned after a re-ban
- **GIVEN** caller L's permanent-ban appeal was `rejected`, the ban was later lifted by a manual unban, and L was permanently banned again with `banned_at` later than that appeal's `created_at`
- **WHEN** L reads their appeal status
- **THEN** the response is the empty/no-appeal result

#### Scenario: A NULL banned_at keeps a same-type rejection
- **GIVEN** caller M is permanently banned with `banned_at IS NULL` (banned before V42)
- **AND** M's latest appeal is `rejected` with `action_type = 'permanent_ban'`
- **WHEN** M reads their appeal status
- **THEN** the response reports `status = 'rejected'`

### Requirement: Decision outcome surfaced via status read and an in-app notification

The appeal decision SHALL be surfaced to the user through the own-appeal-status read AND proactively through one in-app `notifications` row of type `appeal_decided`, written by the admin approve / reject action inside the decision transaction (see `admin-appeal-review` § "Appeal decisions insert an appeal_decided notification atomically" for the write and `in-app-notifications` § "appeal_decided emit site and body_data shape" for the row shape). Delivery is **in-app feed only**: deciding an appeal MUST NOT enqueue or dispatch an FCM push (operator decision 2026-10-04 — no `PushCopy` case and no `NotificationDispatcher` call for `appeal_decided`). The status read remains the surface for the free-text `decision_reason` and for an appellant who is still banned (and therefore 403'd from the notifications feed) when the decision lands.

#### Scenario: Decision visible on the next status read
- **GIVEN** an admin transitions caller A's appeal to `approved`
- **WHEN** A next reads their appeal status
- **THEN** the response reports `status = 'approved'`

#### Scenario: Approving an appeal surfaces an in-app notification in the appellant's feed
- **WHEN** an admin approves caller A's pending appeal (lifting the ban)
- **THEN** exactly one `notifications` row with `user_id = A` and `type = 'appeal_decided'` is inserted AND it is returned by A's next `GET /api/v1/notifications`

#### Scenario: Rejecting an appeal still records the in-app notification
- **WHEN** an admin rejects caller A's pending appeal (A stays banned, so A's feed read is 403 until access returns)
- **THEN** exactly one `notifications` row with `user_id = A` and `type = 'appeal_decided'` is inserted (it becomes visible in A's feed once A can authenticate again)

#### Scenario: Deciding an appeal dispatches no FCM push
- **WHEN** an admin approves or rejects an appeal
- **THEN** no FCM push is dispatched for the `appeal_decided` row (the decision path never calls the `NotificationDispatcher`; the outcome is in-app only)

### Requirement: The live moderation action's start and origin are recorded on users

Flyway migration `V42__moderation_action_start_and_appeal_supersede.sql` SHALL add two nullable columns to `users`:
- `banned_at TIMESTAMPTZ`: when the live moderation action started.
- `ban_origin TEXT` with `CHECK (ban_origin IN ('admin', 'csam'))`: which subsystem imposed it.

The version number MUST be re-verified as the next free version before merge.

Every write that starts a moderation action SHALL set `banned_at = NOW()` and `ban_origin` in the same `UPDATE` that sets `is_banned = TRUE`:

| Write | `ban_origin` |
|---|---|
| Admin suspend (`POST /admin/users/{id}/suspend`) | `'admin'` |
| Report-queue `suspend_author_7d` resolution | `'admin'` |
| Admin permanent ban (`POST /admin/users/{id}/ban`) | `'admin'` |
| Report-queue `ban_author` resolution | `'admin'` |
| CSAM takedown (`csam-detection`) | `'csam'` |

A write that starts no action SHALL leave both columns unchanged:
- an idempotent no-op (already permanently banned, or a CSAM re-trigger on a CSAM-origin ban);
- an unban (manual, worker, or appeal approval);
- a shadow ban.

Both columns are read only while `is_banned = TRUE`. A NULL `banned_at` means "start unknown" (a row banned before V42, or seeded directly), and readers SHALL treat it conservatively.

The migration SHALL also set `ban_origin = 'csam'` and `suspended_until = NULL` on every `is_banned = TRUE` user that has a `csam_takedown` `admin_actions_log` row targeting them. Clearing `suspended_until` converges a user the pre-V42 takedown left suspended (it skipped an already-suspended uploader) on the permanent CSAM ban the fixed takedown applies, so the unban worker cannot lift it. It SHALL NOT backfill `banned_at`.

#### Scenario: Suspension stamps the action start and admin origin
- **GIVEN** user U is not banned
- **WHEN** an admin suspends U
- **THEN** U has `is_banned = TRUE`, a non-NULL `suspended_until`, `banned_at` set to the suspension transaction's time, and `ban_origin = 'admin'`

#### Scenario: Escalation to a permanent ban re-stamps the action start
- **GIVEN** user U is suspended with `banned_at = T1`
- **WHEN** an admin permanently bans U at a later time T2
- **THEN** U has `suspended_until IS NULL`, `banned_at = T2`, and `ban_origin = 'admin'`

#### Scenario: A report-queue resolution stamps the action start
- **WHEN** an admin resolves a report-queue item with `ban_author` or `suspend_author_7d`
- **THEN** the author's `banned_at` is set to the resolution transaction's time and `ban_origin = 'admin'`

#### Scenario: A no-op ban leaves the stamp unchanged
- **GIVEN** user U is permanently banned with `banned_at = T1`
- **WHEN** an admin issues the permanent ban again (the no-op outcome)
- **THEN** U's `banned_at` is still `T1`

#### Scenario: Legacy CSAM bans are backfilled with the CSAM origin
- **GIVEN** before V42, user U is `is_banned = TRUE` and has a `csam_takedown` audit row targeting U
- **WHEN** V42 runs
- **THEN** U has `ban_origin = 'csam'` and `banned_at IS NULL`

#### Scenario: A legacy CSAM takedown left as a suspension is escalated
- **GIVEN** before V42, user U is suspended (`suspended_until > NOW()`), has a `csam_takedown` audit row targeting U, and has a `pending` `suspension` appeal
- **WHEN** V42 runs
- **THEN** U has `ban_origin = 'csam'`, `suspended_until IS NULL`, and the appeal is `superseded`

### Requirement: A new moderation action supersedes the pending appeal

Every write that starts a moderation action SHALL, in the same transaction, transition the subject's `pending` appeal (if any) to `status = 'superseded'`, setting `reviewed_at = NOW()` and leaving `reviewed_by` NULL. Such writes are listed in "The live moderation action's start and origin are recorded on users". This covers a new suspension, a re-suspension, an escalation from a suspension to a permanent ban (admin or CSAM), and a CSAM origin stamp on an admin-origin ban.

A superseded appeal is not a decision:
- it writes no `appeal_decided` notification and no audit row of its own;
- it no longer counts as pending, so the subject may immediately submit a new appeal against the live action, subject to the daily rate limit.

The supersede SHALL run after the `users` row is locked or updated, so every ban path takes the `users` → `appeals` lock order that approval also follows (see `admin-appeal-review`).

V42 SHALL supersede, once, every `pending` appeal whose `action_type` differs from its subject's live action (`suspended_until IS NULL → 'permanent_ban'`, otherwise `'suspension'`) while the subject is `is_banned = TRUE`.

#### Scenario: Escalating a suspension supersedes the pending suspension appeal
- **GIVEN** user U is suspended and has a `pending` appeal with `action_type = 'suspension'`
- **WHEN** an admin permanently bans U
- **THEN** that appeal has `status = 'superseded'` and a non-NULL `reviewed_at`
- **AND** no `appeal_decided` notification is inserted for it

#### Scenario: The user can appeal the live action after the supersede
- **GIVEN** user U's pending suspension appeal was superseded by an escalation to a permanent ban
- **WHEN** U reads their appeal status and then submits a new appeal
- **THEN** the status read returns the no-appeal result (`has_appeal = false`)
- **AND** the submission returns HTTP 201 with a new `pending` appeal whose `action_type = 'permanent_ban'`

#### Scenario: A CSAM escalation supersedes the pending appeal
- **GIVEN** user U is suspended with a `pending` suspension appeal
- **WHEN** the CSAM takedown bans U
- **THEN** the appeal has `status = 'superseded'`

#### Scenario: A no-op ban supersedes nothing
- **GIVEN** user U is permanently banned and has a `pending` appeal with `action_type = 'permanent_ban'`
- **WHEN** an admin issues the permanent ban again (the no-op outcome)
- **THEN** the appeal is still `pending`

#### Scenario: V42 supersedes legacy stale pending appeals
- **GIVEN** before V42, user U is permanently banned and has a `pending` appeal with `action_type = 'suspension'`
- **WHEN** V42 runs
- **THEN** that appeal has `status = 'superseded'`

