## Context

`signInUiState()` (`SignInUiState.kt`) is the single projection from the sign-in outcome to the CTA. It maps `SignInOutcome.Banned` to `ctaEnabled = false`, and `SignInScreen` guards the tap with that same flag. `SignInViewModel` holds the banned outcome while `AppealSession` holds an appeal token (#587), so a back from the appeal returns to the banned state. The appeal's re-sign-in exits drop the token, and that consumes the outcome.

The backend answers every `/signin` from an `is_banned` user with `403 account_banned`, a fresh `scope=appeal` token (≤1 h) and `suspended_until`. `SuspensionUnbanWorker` clears expired suspensions; an admin unban or an approved appeal clears the others. `AuthRateLimiter` caps `/signin` at 10 per minute per hashed IP. The check runs before body parsing and id-token verification, so it caps any caller, banned or not.

## Goals / Non-Goals

**Goals:**

- A banned user can re-check the account from the banned sign-in screen without restarting the app.
- A re-check shows the current state: refreshed banned copy, Home, or the rate-limited state.

**Non-Goals:**

- No automatic re-check (on resume or on a timer). A tap is explicit, and the limiter bounds it.
- No change to the appeal screen, the appeal token, or the backend.
- No change to the non-banned states.

## Decisions

**D1. Enable the CTA in the pure projection, not in the screen.** `signInUiState(Banned, inFlight = false)` returns `ctaEnabled = true`. The screen's `enabled` flag and its tap guard both read `ctaEnabled`, so they flip together and the in-flight guard is unchanged. iOS and Android share this commonMain code.

**D2. Hide the appeal entry while a re-check is in flight.** The projection already hides the banner in flight; the VM-owned `showAppealEntry` becomes `outcome is Banned && !inFlight`. Before this change, Banned and in-flight could never coincide, because the CTA was disabled. Without D2, a user could open the appeal while the ceremony runs, and a `200` would then navigate Home from underneath the appeal on the next composition. Hiding is visual only, so `onAppealOpened()` also refuses (returns `false`, and the screen does not open the appeal) while a re-check is in flight; a same-frame or accessibility click cannot slip through.

**D3. A cancelled re-check keeps the banned outcome.** `applyOutcome(Cancelled)` keeps a held `Banned` outcome and clears only the in-flight flag. Dismissing the account picker re-checks nothing. Showing the plain initial screen would hide the appeal entry while the appeal token is still held, and could suggest the ban was lifted.
- *Alternative considered:* map the cancel to the initial state, as for any non-banned attempt. Rejected for the reasons above.
- Network, invalid-token and rate-limited results stay as specified. They are real attempts, so they show their own banner. The next successful `403` brings the banned state back.

**D4. Keep the #587 token-drop consumption.** With the CTA usable, its remaining job is copy correctness. After an approved decision's re-sign-in, or a rejected appeal token, the re-routed screen must not show a stale ban. A re-check that ends in a fresh `403` calls `AppealSession.set(newToken)`. `isHeld` is distinct-until-changed and stays `true`, so the new banned outcome is not consumed.

**D5. Two bounds on re-checks.** UI re-checks are bounded by the Google ceremony itself: every tap opens the account picker (`GoogleSignInClient` sets `setAutoSelectEnabled(false)` and `setFilterByAuthorizedAccounts(false)`), so taps are slow and each one is a deliberate pick. Scripted floods are bounded by the 10/min per-IP `/signin` cap, which runs before any id-token verification or appeal-token minting. There is no per-user sign-in cap, and on rotating-egress CGNAT the per-IP buckets differ per connection, so the cap bounds floods, not one user's taps. The disabled CTA was never a server-side control: a direct API caller could always repeat `/signin`, so the server's exposure is unchanged. The existing route test covers banned users only within the cap. A new test asserts the over-cap `429` for a banned caller, and that no token is minted past the cap.

**D6. Map only the backend's own codes (found in review).** Making the CTA usable makes the `403`/`404` branches reachable in-process, so their loose matching now matters. `AuthRepository` matched any `403` as a ban and any `404` as "no account", while the spec names `account_banned` and `user_not_found`. An edge/WAF `403` or `404` in front of the origin (api-staging is behind Cloudflare) would have shown ban copy or routed to the age gate. Both branches now check the code, and any other `403`/`404` is the network state. A `user_not_found` re-check also drops the held appeal token, since the account it belonged to is gone (or the user picked another Google account).

## Risks / Trade-offs

- **A banned user can spend their per-IP sign-in budget on re-checks.** This is bounded: the window is one minute, and the `429` maps to the rate-limited banner with "Coba lagi". Other users behind the same CGNAT IP share the budget, the same exposure any sign-in already has. The cap was sized with that in mind (#408).
- **Spec reversal.** Three reviewed changes carried the disabled CTA. The operator decision is recorded in `proposal.md`. The superseded scenario is replaced, not left contradictory.
