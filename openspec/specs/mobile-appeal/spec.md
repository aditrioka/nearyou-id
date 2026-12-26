# mobile-appeal Specification

## Purpose
The mobile appeal surface: the sign-in banned-state entry (shown when sign-in returns `SignInOutcome.Banned`, or when a live session's refresh is refused for the ban, carrying the limited appeal token), the appeal submission form (multiline `appeal_text`, 1000-char counter) with each `AppealOutcome` mapped to a distinct non-crashing state, and the latest-status display (pending / approved / rejected + reason), also reachable signed-in from an `appeal_decided` notification (status read through the session). The entry and the form serve both banned sub-states, suspension and permanent ban; the server derives the appeal's action type.
## Requirements
### Requirement: Sign-in banned-state appeal entry

The sign-in/banned screen SHALL show an "Ajukan banding" entry that navigates to the appeal screen whenever the sign-in 403 is `account_banned`, or a live session's refresh is refused with it, for **both** banned sub-states. Those sub-states are a suspension (non-null `suspended_until`) and a permanent ban (null, absent or unparseable `suspended_until`, per `mobile-auth-signin`). The sub-state still selects the banner copy:
- `signin_error_suspended` for a suspension;
- `signin_error_banned` for a permanent ban.

The discriminator is null-ness, matching the server-side `content-moderation-appeal` derivation (`suspended_until IS NULL → permanent_ban`). A non-null value already in the past (the unban worker has not yet cleared `is_banned`) still selects the suspension copy. The entry MUST NOT be shown after a successful (un-actioned) sign-in.

The entry lives at **sign-in, not Settings**. A banned or suspended user is 403'd at the auth boundary: every authenticated request is rejected while `is_banned = TRUE` by the per-request `AuthPlugin` gate. That enforcement is the per-request `is_banned` check, **not** `token_version` revocation; the shipped suspend and ban actions (the CSAM handler's ban excepted) do not bump `token_version` (cf. the `docs/06` § Suspension reconciliation tracked in #377). So neither sub-state holds a usable in-app session from which to open Settings.

The limited appeal token is captured, with the sub-state, from the `account_banned` 403 body into the in-memory appeal-session holder: at sign-in, or when the server refuses to refresh a live session (`mobile-auth-signin` § "A ban during use shows its reason on SignInScreen"). While a token is held, a newly opened sign-in screen SHALL start in that banned sub-state, with the entry. All copy MUST come from `:shared:resources` CMP Resources (no hardcoded UI strings).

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

### Requirement: Appeal submission form

The appeal screen SHALL present a multiline `appeal_text` field with a 1000-character limit reflected in a visible counter, and a submit action. Submission goes through `AppealRepository` (over the shared `HttpClient`) which exposes a sealed `AppealOutcome`. The screen state is held by an androidx `ViewModel` (commonMain) exposing one `StateFlow<AppealUiState>`; the `AppealRoute` NavKey is `@Serializable` and registered in the polymorphic navigation `SerializersModule`.

#### Scenario: Successful submission shows the pending state
- **GIVEN** the user has typed a valid appeal reason
- **WHEN** the user submits and the backend returns 201
- **THEN** the screen transitions to the pending-appeal state showing the submission was received

#### Scenario: Character limit is enforced in the field
- **WHEN** the user's `appeal_text` reaches 1000 characters
- **THEN** further input is prevented or visibly flagged, and the counter reflects the limit

### Requirement: Appeal outcome state mapping

The screen SHALL map each `AppealOutcome` to a distinct, non-crashing UI state: success → pending view; already-pending → an "appeal already under review" state surfacing the existing status; rate-limited → a "try again later" state; not-eligible/other failure → a recoverable error state. A network/transport failure MUST degrade to a retryable error, never a crash.

#### Scenario: Already-pending appeal surfaces the existing status
- **GIVEN** the user already has a pending appeal
- **WHEN** the user opens the appeal screen (which fetches the own-appeal-status on entry, before showing the form)
- **THEN** the screen shows the existing pending status rather than an empty form or an error

#### Scenario: Rate-limited submission shows a try-later state
- **WHEN** submission returns the rate-limit outcome
- **THEN** the screen shows a non-error "try again later" message and does not crash

### Requirement: Appeal status display

The appeal screen SHALL display the latest appeal status from the own-appeal-status read: `pending`, `approved`, or `rejected` (with the `decision_reason` when present).

#### Scenario: Rejected status with reason is shown
- **GIVEN** the user's latest appeal is `rejected` with a `decision_reason`
- **WHEN** the user opens the appeal screen
- **THEN** the rejected status and the decision reason are displayed

### Requirement: Appeal screen opened from a notification reads status through the signed-in session

The appeal screen SHALL also be reachable from an `appeal_decided` notification (per `mobile-notifications-list`), i.e. by a signed-in, non-banned user who holds NO limited appeal token. When the in-memory `AppealSession` holds no appeal token, the on-entry own-appeal-status read SHALL go through the shared bearer-authenticated `HttpClient` (the Auth plugin attaches — and refreshes — the normal access token; the backend appeal realm accepts it) instead of short-circuiting to the re-sign-in state. When an appeal token IS held (the banned sign-in path), the read SHALL keep using it on the raw client exactly as before. A `401` on either path SHALL still map to the session-redirect (re-sign-in) state, so a restored back stack with neither an appeal token nor a usable session still ends at sign-in. Submission is unchanged: it requires the appeal token (a missing token still routes to re-sign-in).

Two guards keep "appeal token held" synonymous with "on the banned sign-in path": (1) a **successful sign-in SHALL drop any held appeal token** (`AppealSession.clear()`), so a stale token from an earlier banned attempt never routes a signed-in user's read through the raw appeal client; (2) when NO appeal token is held AND the token store holds NO session, the status read SHALL resolve to the session-redirect state **without issuing a network request** (no refresh attempt, no app-wide session-invalidation side effects — the same quiet redirect as before this change).

An **approved** decision read through the signed-in session SHALL render the approved outcome with copy stating the account is active again (`appeal_approved_body_active`) and NO re-sign-in action (the user already holds a live session); an approved decision read through the appeal token keeps the shipped re-sign-in action. A rejected decision renders the rejected surface (with the `decision_reason` when present) on both paths; its body copy SHALL be accurate whether or not the moderation action is still in effect (a rejected appellant reaching the screen through the session has, by construction, regained access).

#### Scenario: No appeal token reads status through the signed-in session
- **GIVEN** `AppealSession` holds no appeal token AND the signed-in session's `GET /api/v1/appeals` returns a `rejected` appeal with a `decision_reason`
- **WHEN** the appeal screen opens
- **THEN** the status read is issued without an appeal token (through the session client) AND the rejected status and the decision reason are displayed

#### Scenario: Approved decision via the signed-in session shows no re-sign-in action
- **GIVEN** `AppealSession` holds no appeal token AND the session read returns an `approved` appeal
- **WHEN** the appeal screen renders the decision
- **THEN** the approved title and the "account active again" copy are shown AND no re-sign-in action is rendered

#### Scenario: Approved decision via the appeal token keeps the re-sign-in action
- **GIVEN** `AppealSession` holds an appeal token AND the read returns an `approved` appeal
- **WHEN** the appeal screen renders the decision
- **THEN** the shipped approved surface with its re-sign-in action is shown

#### Scenario: No appeal token and an unusable session routes to re-sign-in
- **GIVEN** `AppealSession` holds no appeal token AND the session read returns `401`
- **WHEN** the appeal screen opens
- **THEN** the session-redirect (re-sign-in) state is shown

#### Scenario: No appeal token and no stored session redirects without a network read
- **GIVEN** `AppealSession` holds no appeal token AND the token store holds no session (e.g. a restored back stack after process death on the banned path)
- **WHEN** the appeal screen opens
- **THEN** the session-redirect (re-sign-in) state is shown AND no `GET /api/v1/appeals` request is issued

#### Scenario: A successful sign-in drops a held appeal token
- **GIVEN** an earlier banned sign-in stored an appeal token in `AppealSession`
- **WHEN** a later sign-in succeeds
- **THEN** `AppealSession` holds no appeal token (a subsequent appeal-screen read goes through the signed-in session)

#### Scenario: Rejected decision via the signed-in session shows the reason
- **GIVEN** `AppealSession` holds no appeal token AND the session read returns a `rejected` appeal with a `decision_reason`
- **WHEN** the appeal screen renders the decision
- **THEN** the rejected title, the rejected body, and the decision reason are shown AND no re-sign-in action is rendered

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
- **THEN** the appeal screen resolves to the session-redirect (re-sign-in) state without issuing a network request, and the sign-in screen's banned outcome is consumed so the screen is back at its initial state (no stale ban copy; the CTA is enabled in the banned state too, per `mobile-auth-signin`)

