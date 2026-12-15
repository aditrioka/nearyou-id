## RENAMED Requirements

- FROM: `### Requirement: Process death on AgeGateScreen routes to SignInScreen on relaunch`
- TO: `### Requirement: Process death on AgeGateScreen relaunches to an unauthenticated surface`

## MODIFIED Requirements

### Requirement: Process death on AgeGateScreen relaunches to an unauthenticated surface

The verified Google `id_token` is held in the in-memory `PendingSignupIdentity` holder only (never persisted, never written to the serialized back stack — see § AgeGateScreen reuses the verified Google identity and design Decision 4). If the host process dies while the user is on `AgeGateScreen` (Android process death, iOS termination) before signup completes, the `id_token` is lost. Two relaunch paths SHALL both land the user on an unauthenticated surface with no stale-token state, no stuck splash, and no crash:

- **Cold back stack** — if the back stack is not restored, the seeded `RootRoute` re-evaluates: `RootRouterScreen` finds no persisted `TokenPair` (signup never wrote one) and routes to `GuestHomeRoute`, or to `SignInRoute` if the server had refused a sign-up on this device, per `mobile-auth-signin`.
- **Restored back stack** — because Nav3's back stack is saveable, a restored stack MAY include `AgeGateRoute`. Since the in-memory `PendingSignupIdentity` does NOT survive process death, `AgeGateScreen` SHALL detect the absent pending identity on entry and emit a one-shot re-route to `SignInRoute`; it MUST NOT render the signup form without a pending identity, MUST NOT crash, and MUST NOT hang.

#### Scenario: Process death mid-signup relaunches to the guest home (cold back stack)

- **GIVEN** the user reached `AgeGateScreen` carrying a verified Google identity but has NOT completed signup (no `201`, so `SecureTokenStore` holds no `TokenPair`) AND no sign-up was refused on this device
- **WHEN** the host process is killed (Android process death / iOS termination), the back stack is NOT restored, AND the app is relaunched with `RootRoute` re-evaluating
- **THEN** `SecureTokenStore.read()` returns `null` AND the routing decision is `GuestHomeRoute` (the prior `AgeGateScreen` + its identity are NOT restored — the user starts a fresh sign-in from there) AND no crash and no indefinite splash occurs

#### Scenario: Restored back stack on AgeGateRoute with absent identity re-routes to SignInScreen

- **GIVEN** a back stack restored to `[GuestHomeRoute, SignInRoute, AgeGateRoute]` after process death, with the in-memory `PendingSignupIdentity` holder now empty (it did not survive the process death)
- **WHEN** `AgeGateScreen` is composed for the restored `AgeGateRoute` entry
- **THEN** `AgeGateScreen` detects the absent pending identity and emits a one-shot re-route to `SignInRoute`, the only entry on the resulting back stack; the signup form is NOT rendered without an identity, and no crash and no indefinite splash occurs
