## Why

A permanently-banned user has no in-app way to contest the ban: the sign-in screen shows "Hubungi support" copy and hides the "Ajukan banding" entry whenever the 403's `suspended_until` is null (`mobile-appeal` § "Permanent-ban appellants are routed to support (in-app entry deferred)"). The rest of the appeal loop already handles permanent bans:

- The backend mints an appeal token for every banned user and accepts `action_type = 'permanent_ban'` appeals.
- The admin review queue is owner/admin-gated since #491 / PR #513, so a moderator cannot lift a permanent ban through an appeal.

The deferral's only named blocker is gone, and its tracker was lost when #391 closed. Issue #503 (STG-5) picks it up so every in-scope moderation path works on staging before production spend.

## What Changes

- **Mobile sign-in**: the banned sign-in state shows the "Ajukan banding" entry for **both** sub-states, suspension and permanent ban. The banner copy stays split:
  - A suspension keeps `signin_error_suspended`.
  - A permanent ban keeps `signin_error_banned`, re-worded to say the account is permanently deactivated and that the user can appeal. It no longer says "Hubungi support".
- **Mobile appeal screen**: no behavior change. The existing form, its 1000-char counter and the submit / pending / already-pending / rate-limited / not-eligible / transport-error / decided states serve a permanent-ban appellant unchanged. The screen's copy is already action-agnostic.
- **Safe degrade**: an absent or unparseable `suspended_until` still resolves to the permanent sub-state, which now also shows the entry. Eligibility stays server-derived: a caller who is no longer banned gets `409 no_actionable_moderation`, which renders the inline "not eligible" error.
- **Removed**: the deferred-support requirement and the orphaned `appeal_contact_support` string, which no code renders.
- **Docs**: `docs/03-UX-Design.md` § Suspension UX now says a permanent ban gets the in-app appeal entry.
- **Backend**: no new carve-out. The ban-exempt appeal realm, the scope-confined appeal token, the one-pending guard, the daily cap and the length guard already cover permanent bans. One fix: the own-status read (`GET /api/v1/appeals`) now ignores, for a caller who is still banned, a decided appeal from an earlier action. Without it, a user re-banned after an earlier appeal would see that stale read-only decision instead of the form.
- **Admin**: no code change. The owner/admin-gated review queue already lists permanent-ban appeals; the change verifies it end to end.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-appeal`: the sign-in appeal entry shows for a permanent ban too. The "routed to support (in-app entry deferred)" requirement is replaced by one that routes a permanent-ban appellant to the in-app appeal form.
- `mobile-auth-signin`: the 403 `account_banned` mapping changes for the permanent sub-state. It shows the re-worded `signin_error_banned` copy and now surfaces the appeal entry. The safe-degrade note is updated to match.
- `content-moderation-appeal`: the "Own-appeal-status read" requirement scopes the read to the caller's current moderation action.
- `auth-signin`: the "Banned user blocked at sign-in" requirement no longer says a permanent ban routes to the support path.
- `shared-resources`: the "Foundational Bahasa Indonesia string surface" requirement pins `signin_error_banned` byte-for-byte; it is updated to the re-worded copy.

## Impact

- **Code**: `mobile/app/.../screens/auth/SignInViewModel.kt` (the entry gate), `SignInUiState.kt` / `AuthRepository.kt` (KDoc only), and `shared/resources/.../values/strings.xml` (`signin_error_banned` re-worded, `appeal_contact_support` removed).
- **Tests**: `SignInViewModelTest`, `SignInScreenTest` and the `AuthRepository` banned-mapping tests flip their permanent-ban "no entry" assertions. A new screen test covers the permanent-ban entry opening the appeal.
- **Backend**: `appeal/AppealService.kt` (`latestStatus`) and `AppealEndpointsTest` (three new own-status cases); a comment in `auth/routes/AuthRoutes.kt`.
- **APIs / schema / dependencies**: no migration, no new route, no new field, no new library. The `GET /api/v1/appeals` shape is unchanged; only which row it returns for a re-banned caller.
- **Docs**: `docs/03-UX-Design.md` § Suspension UX.
- **Closes** #503.
