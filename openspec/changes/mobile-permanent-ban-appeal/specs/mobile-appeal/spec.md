## MODIFIED Requirements

### Requirement: Sign-in banned-state appeal entry

The sign-in/banned screen SHALL show an "Ajukan banding" entry that navigates to the appeal screen whenever the sign-in 403 is `account_banned`, for **both** banned sub-states. Those sub-states are a suspension (non-null `suspended_until`) and a permanent ban (null, absent or unparseable `suspended_until`, per `mobile-auth-signin`). The sub-state still selects the banner copy:
- `signin_error_suspended` for a suspension;
- `signin_error_banned` for a permanent ban.

The discriminator is null-ness, matching the server-side `content-moderation-appeal` derivation (`suspended_until IS NULL → permanent_ban`). A non-null value already in the past (the unban worker has not yet cleared `is_banned`) still selects the suspension copy. The entry MUST NOT be shown after a successful (un-actioned) sign-in.

The entry lives at **sign-in, not Settings**. A banned or suspended user is 403'd at the auth boundary: every authenticated request is rejected while `is_banned = TRUE` by the per-request `AuthPlugin` gate. That enforcement is the per-request `is_banned` check, **not** `token_version` revocation; the shipped suspend and ban actions (the CSAM handler's ban excepted) do not bump `token_version` (cf. the `docs/06` § Suspension reconciliation tracked in #377). So neither sub-state holds a usable in-app session from which to open Settings.

The limited appeal token is captured from the sign-in 403 body into the in-memory appeal-session holder regardless of sub-state. All copy MUST come from `:shared:resources` CMP Resources (no hardcoded UI strings).

#### Scenario: Suspended sign-in surfaces the appeal entry
- **GIVEN** a sign-in attempt returns 403 (`account_banned`) carrying an `appeal_token` AND a non-null `suspended_until`
- **WHEN** the user is on the resulting banned sign-in screen
- **THEN** the suspension copy and an "Ajukan banding" entry are shown, and the entry navigates to the appeal screen

#### Scenario: A non-null past suspended_until (unban-worker lag) still routes to suspension
- **GIVEN** a sign-in attempt returns 403 (`account_banned`) carrying an `appeal_token` AND a non-null `suspended_until` whose timestamp is already in the past (the unban worker has not yet cleared `is_banned`)
- **WHEN** the user is on the resulting banned sign-in screen
- **THEN** the suspension sub-state applies: the suspension copy and the "Ajukan banding" entry are shown (the discriminator is null-ness, not future-ness)

#### Scenario: Permanent ban surfaces the appeal entry
- **GIVEN** a sign-in attempt returns 403 (`account_banned`) carrying an `appeal_token` AND a null `suspended_until`
- **WHEN** the user is on the resulting banned sign-in screen
- **THEN** the permanent-ban copy (`signin_error_banned`) and an "Ajukan banding" entry are shown, and tapping the entry navigates to the appeal screen

#### Scenario: Successful (un-actioned) sign-in shows no appeal entry
- **GIVEN** the user is not under any moderation action
- **WHEN** sign-in succeeds
- **THEN** no appeal entry is shown

## REMOVED Requirements

### Requirement: Permanent-ban appellants are routed to support (in-app entry deferred)
**Reason**: Issue #503 lifts the deferral. Its only blocker, the appeal-review role gate (#491), shipped in PR #513: approving any appeal is owner/admin-only, so a moderator can no longer lift a permanent ban through the appeal queue. The backend already accepts `action_type = 'permanent_ban'` appeals through the same ban-exempt realm.
**Migration**: Replaced by "Permanent-ban appellants use the in-app appeal form" (below). The orphaned `appeal_contact_support` string is removed. `signin_error_banned` is re-worded from the "Hubungi support" copy to the appeal-aware permanent-ban copy.

## ADDED Requirements

### Requirement: Permanent-ban appellants use the in-app appeal form

A permanently-banned user (`is_banned = TRUE`, `suspended_until IS NULL`, surfaced via the 403's null `suspended_until`) SHALL reach the same in-app appeal surface as a suspended user, through the sign-in "Ajukan banding" entry. That surface is the form, the 1000-char counter, the outcome state mapping and the status display.

The appeal screen SHALL NOT branch on the action type. Its copy is action-agnostic, and the backend derives `action_type = 'permanent_ban'` server-side from the `users` row; the client never sends it.

Every protection on the submission comes from the shipped `content-moderation-appeal` endpoint unchanged:
- the ban-exempt, scope-confined appeal realm;
- the one-pending-appeal guard (`409 appeal_already_pending`);
- the per-user daily cap (`429`);
- the 1000-char length guard (`400`);
- the server-derived eligibility (`409 no_actionable_moderation`).

This change adds no endpoint, no new realm carve-out and no new client-supplied field. A permanent-ban appeal lands in the owner/admin-gated `/admin/appeals` queue (`admin-appeal-review`) with `action_type = 'permanent_ban'`.

#### Scenario: Permanently-banned user submits an appeal from the sign-in screen
- **GIVEN** a sign-in attempt returned 403 (`account_banned`) with a null `suspended_until` and an `appeal_token`, and the user has never appealed
- **WHEN** the user taps "Ajukan banding", types a reason and submits, and the backend returns 201
- **THEN** the appeal screen shows the pending-appeal state

#### Scenario: Permanently-banned user with a pending appeal sees its status
- **GIVEN** a permanently-banned user already has a `pending` appeal
- **WHEN** the user opens the appeal screen from the sign-in entry
- **THEN** the screen shows the existing pending status rather than an empty form, and a re-submit is not offered

#### Scenario: Permanent-ban entry with no appeal token routes to re-sign-in
- **GIVEN** a permanent-ban sign-in 403 that carried no `appeal_token` (so `AppealSession` holds none) and the token store holds no session
- **WHEN** the user taps "Ajukan banding"
- **THEN** the appeal screen resolves to the session-redirect (re-sign-in) state without issuing a network request, and the sign-in screen's banned outcome is consumed so the CTA is usable again
