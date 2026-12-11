## Why

On the banned sign-in screen, "Masuk dengan Google" is disabled for both sub-states, suspension and permanent ban (`mobile-auth-signin`: "CTA disabled … to prevent retry"). The screen therefore cannot re-check the account while the app process lives:

- **Escalation:** a ban escalated from suspension to permanent keeps showing the stale suspension copy.
- **Lifted ban:** when an admin unbans the account or the suspension-expiry worker lifts it, the CTA stays disabled. The only exits are a force-stop, or re-opening the appeal after its 1-hour token TTL lapses.

Issue #648 reported this from the STG-41 staging smoke (2026-12-11) as "the button does nothing after backing out of the appeal screen". The trigger in that report is wrong: the CTA is disabled by spec from the moment the `403` arrives, before any appeal visit. The staging recording shows it greyed out on the first suspension screen. No in-flight flag or Credential Manager state is stuck, and logcat is silent because the button is disabled.

The operator decided on 2026-12-11 to enable the CTA so a tap re-checks the account. This supersedes the retry-prevention decision carried by `appeal-sign-in-ban-distinction` (#418), `mobile-permanent-ban-appeal` (#503) and #587. That decision only blocked an in-app retry: a restart already re-runs sign-in. The real bounds are the Google account picker on every tap (UI re-checks) and the `/signin` per-IP limiter (#408, scripted floods).

## What Changes

- **Mobile sign-in, banned state**: the banner and the "Ajukan banding" entry stay. The CTA is now enabled (label `cta_signin_google`), and a tap re-runs the full sign-in flow:
  - A fresh `403` re-captures the new appeal token and re-derives the sub-state and its copy from the new `suspended_until`, so an escalation now shows the permanent-ban copy.
  - A `200` (admin unban, approved appeal, expired suspension) goes to `HomeRoute`.
  - A `429` shows the existing rate-limited state.
  - A cancelled re-check (the account picker dismissed) keeps the banned state, because nothing was re-checked.
  - While a re-check is in flight, the CTA shows `signin_loading` disabled and the banner and the appeal entry are hidden.
- **Unchanged**: a plain back from the appeal still returns to the banned state (#587). The appeal's re-sign-in exits still consume the banned outcome when they drop the appeal token, so no stale ban shows after an approved decision.
- **Sign-in `403`/`404` mapping (found in review)**: only a `403` with `error = "account_banned"` maps to a banned sub-state, and only a `404` with `error = "user_not_found"` routes to the age gate, as the spec already says. Any other `403`/`404` (an edge/WAF response in front of the origin) is now the network state instead of ban copy or a signup. A `user_not_found` re-check drops the held appeal token.
- **Appeal entry in flight**: `onAppealOpened()` refuses while a re-check is in flight, so a same-frame or accessibility click cannot open the appeal underneath a re-check that may navigate Home.
- **Backend**: no code change. A new route test pins that a banned caller's repeated `/signin` calls are capped like any caller (`403` with an appeal token within the cap, `429` past it, no token minted).
- **Docs**: `docs/03-UX-Design.md` § Suspension UX describes the enabled re-check CTA.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-auth-signin`: the "Backend error codes are mapped to user-facing copy with no fallthrough" requirement. The `403` banned sub-states keep the CTA enabled, and a tap re-checks the account. The "Banned banner CTA does not invoke signInWithGoogle when tapped" scenario is replaced by re-check scenarios: still banned (refreshed copy), suspension expired, admin unban, cancelled, rate-limited. The `UserCancelled` bullet covers a cancelled re-check. The network bullet covers a non-`account_banned` `403`, with a new scenario, and the `404` bullet clears a held appeal token.
- `mobile-appeal`: the "Permanent-ban appellants use the in-app appeal form" requirement. The no-token scenario no longer says the consumption makes the CTA "usable again"; it returns the screen to its initial state.
- `rate-limit-infrastructure`: the "Application-level rate limits on the unauthenticated auth endpoints" requirement gains a scenario: a banned user's repeated sign-ins are capped like any caller. The requirement text is unchanged; it already says no user class is exempt.

## Impact

- **Code**: `mobile/app/.../screens/auth/SignInUiState.kt` (the banned mapping), `SignInViewModel.kt` (appeal entry hidden in flight; a cancelled re-check keeps the banned outcome), `SignInScreen.kt` (opens the appeal only when the VM allows it), `auth/AuthRepository.kt` (the `account_banned` / `user_not_found` code checks and the `404` token clear), `appeal/AppealSession.kt` (KDoc).
- **Tests**:
  - `SignInUiStateTest`, `SignInViewModelTest`, `SignInScreenTest`: banned CTA assertions flip to enabled, and the re-check scenarios are added.
  - `FakeAuthFlow`: its outcome becomes settable between taps.
  - `AuthRepositoryTest`: a re-check `403` replaces the held token (suspension → permanent → new suspension); a re-check `404` drops it; a non-ban `403` and a non-`user_not_found` `404` map to `NetworkError`.
  - `AppealScreenTest`: the real-NavHost back-from-appeal case re-checks instead of asserting a disabled CTA.
- **Tooling**: `.claude/skills/verify-loop/SKILL.md` records the local real-Google sign-in recipe and the account-picker masking used for this change's evidence.
  - `AuthEndpointRateLimitTest`: a new banned-over-cap case.
- **APIs / schema / dependencies / strings**: none. No migration, no new route, no new string, no new library.
- **Admin**: none.
- **Closes** #648.
