## MODIFIED Requirements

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
