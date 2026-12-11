## ADDED Requirements

### Requirement: CSAM-origin appeals are labelled in the queue and approvable only by the owner

The `GET /admin/appeals` queue SHALL label a row "CSAM" when the appellant is `is_banned = TRUE` with `users.ban_origin = 'csam'` (see `content-moderation-appeal` § "The live moderation action's start and origin are recorded on users"). The label SHALL render as a status chip next to the `action_type` chip, in the frame-23 card idiom.

Approving such an appeal SHALL be restricted to the `owner` role:
- The approve transaction SHALL check the role against the locked `users` row (the same in-transaction role-check pattern `admin-user-moderation` uses for a moderator lifting a permanent ban).
- An `admin` attempting it SHALL receive HTTP 403, with no state change, no audit row, and no notification. The appeal stays `pending`.
- For any role other than `owner`, the queue SHALL replace the row's approve control with a hint that owner approval is required.

Rejecting a CSAM-origin appeal stays available to owner and admin, because rejecting keeps the ban.

#### Scenario: A CSAM-origin appeal is labelled
- **GIVEN** user U is permanently banned with `ban_origin = 'csam'` and has a `pending` appeal
- **WHEN** an owner or admin requests `GET /admin/appeals`
- **THEN** U's row carries the "CSAM" label

#### Scenario: An admin-origin appeal is not labelled
- **GIVEN** user V is permanently banned with `ban_origin = 'admin'` and has a `pending` appeal
- **WHEN** an admin requests `GET /admin/appeals`
- **THEN** V's row carries no "CSAM" label and shows the approve control

#### Scenario: An admin cannot approve a CSAM-origin appeal
- **GIVEN** user U is permanently banned with `ban_origin = 'csam'` and has a `pending` appeal
- **WHEN** an admin with `role = 'admin'` approves the appeal with a valid CSRF token
- **THEN** the response status is 403
- **AND** U stays `is_banned = TRUE`, the appeal stays `pending`, and no `appeal_approved` audit row or `appeal_decided` notification is written

#### Scenario: The owner can approve a CSAM-origin appeal
- **GIVEN** user U is permanently banned with `ban_origin = 'csam'` and has a `pending` `permanent_ban` appeal filed after U's `banned_at`
- **WHEN** an admin with `role = 'owner'` approves the appeal
- **THEN** U has `is_banned = FALSE` and the appeal is `approved`

#### Scenario: The approve control is hidden from a non-owner on a CSAM-origin row
- **GIVEN** user U's pending appeal is CSAM-origin
- **WHEN** an admin with `role = 'admin'` renders `GET /admin/appeals`
- **THEN** U's row shows the owner-approval hint instead of the approve form, and still shows the reject form

#### Scenario: An admin can reject a CSAM-origin appeal
- **GIVEN** user U's pending appeal is CSAM-origin
- **WHEN** an admin with `role = 'admin'` rejects it
- **THEN** the appeal is `rejected` and U stays banned

## MODIFIED Requirements

### Requirement: Approve appeal reuses the unban path

Approving an appeal SHALL run in a single transaction that locks the appellant's `users` row (`FOR NO KEY UPDATE`, which conflicts with every ban and unban write but not with the user's own foreign-key inserts) BEFORE locking the appeal row (`FOR UPDATE`). This is the same `users` → `appeals` order every ban path takes when it supersedes a pending appeal, so approval cannot deadlock against a concurrent ban. The appeal is guarded by `status = 'pending'`; a non-pending appeal is a no-op.

Approving SHALL NEVER lift a moderation action the appeal was not filed against. When the appellant is `is_banned = TRUE` and the live action does not match the appeal, the transaction SHALL instead transition the appeal to `status = 'superseded'` (`reviewed_at` set, `reviewed_by` NULL), lift nothing, write no audit row and no notification, and redirect back to the queue. The live action does not match when either holds:
- the appeal's `action_type` differs from the live action's server-derived type (`suspended_until IS NULL → 'permanent_ban'`, otherwise `'suspension'`);
- `users.banned_at` is non-NULL and later than the appeal's `created_at`.

Otherwise, the transaction SHALL:
- (a) clear the moderation action on the appellant via the canonical unban statement (`UPDATE users SET is_banned = FALSE, suspended_until = NULL`);
- (b) transition the appeal to `status = 'approved'`, setting `reviewed_by` and `reviewed_at`.

This is subject to the owner-only rule for CSAM-origin bans (see "CSAM-origin appeals are labelled in the queue and approvable only by the owner").

The action MUST require a valid CSRF token and be idempotent (re-issuing on an already-approved appeal is a no-op). Approving is **restorative** (it lifts a ban) and is therefore NOT counted by the `admin-destructive-action-rate-limit`, which gates *destructive* admin throughput. The owner/admin auth gate, CSRF, and immutable audit are the controls.

#### Scenario: Approving a suspended user's appeal lifts the suspension
- **GIVEN** appellant A has `is_banned = TRUE`, `suspended_until > NOW()`, and a `pending` `suspension` appeal filed during that suspension
- **WHEN** an admin approves the appeal with a valid CSRF token
- **THEN** A's `users` row has `is_banned = FALSE` and `suspended_until = NULL`, and the appeal is `approved` with `reviewed_by`/`reviewed_at` set

#### Scenario: Approving a permanently-banned user's appeal lifts the ban
- **GIVEN** appellant B has `is_banned = TRUE`, `suspended_until IS NULL` (permanent ban), and a `pending` `permanent_ban` appeal
- **WHEN** an admin approves the appeal
- **THEN** B's `users` row has `is_banned = FALSE` (the unban statement's `suspended_until = NULL` is a harmless no-op here) and the appeal is `approved`

#### Scenario: Re-approving is idempotent
- **GIVEN** an appeal already has `status = 'approved'`
- **WHEN** an admin issues the approve action again
- **THEN** the guarded update affects no rows and the appellant's unban state is unchanged (no error, no double-effect)

#### Scenario: Approve concurrent with the daily unban worker is safe
- **GIVEN** appellant A's suspension window has elapsed and the daily `suspension-unban-worker` has already set `is_banned = FALSE` while A's appeal is still `pending`
- **WHEN** an admin approves the appeal
- **THEN** the guarded transition still moves the appeal `pending → approved` (the `is_banned = FALSE` update is a no-op) with no error or double-unban

#### Scenario: Approving a suspension appeal never lifts a permanent ban
- **GIVEN** appellant C has a `pending` appeal with `action_type = 'suspension'` and is now permanently banned (`is_banned = TRUE`, `suspended_until IS NULL`); for example, the appeal committed concurrently with the escalation, after the ban's supersede ran
- **WHEN** an admin approves the appeal
- **THEN** C stays `is_banned = TRUE` with `suspended_until IS NULL`
- **AND** the appeal has `status = 'superseded'`, with no `appeal_approved` audit row and no `appeal_decided` notification

#### Scenario: Approving an appeal filed before the live action never lifts it
- **GIVEN** appellant D is suspended with `banned_at = T2`, and D has a `pending` `suspension` appeal with `created_at = T1 < T2`
- **WHEN** an admin approves the appeal
- **THEN** D stays suspended and the appeal has `status = 'superseded'`

### Requirement: Reject appeal records the decision

Rejecting an appeal SHALL transition it to `status = 'rejected'` (guarded `WHERE status = 'pending'`), set `reviewed_by`/`reviewed_at`, optionally persist a `decision_reason` (≤1000 chars), and MUST NOT alter the appellant's moderation state (the ban/suspension stands). The transaction SHALL lock the appellant's `users` row (`FOR NO KEY UPDATE`) BEFORE locking the appeal row, the same `users` → `appeals` order approval and every ban path take: the decision notification's foreign-key check locks the `users` row, so locking the appeal first could deadlock against a concurrent ban. The action requires a valid CSRF token; it alters no user state and is therefore NOT counted by the `admin-destructive-action-rate-limit`.

#### Scenario: Rejecting leaves the moderation action in place
- **GIVEN** appellant A is suspended with a `pending` appeal
- **WHEN** an admin rejects the appeal with an optional `decision_reason`
- **THEN** the appeal is `rejected` with the reason stored, and A's `is_banned`/`suspended_until` are unchanged

#### Scenario: Rejecting takes the users lock before the appeal lock
- **GIVEN** another transaction holds appellant A's `users` row `FOR UPDATE` (a concurrent ban or approval)
- **WHEN** an admin rejects A's pending appeal
- **THEN** the reject waits on the `users` row without holding the appeal row, so the other transaction can still lock the appeal
- **AND** once the other transaction ends, the reject completes
