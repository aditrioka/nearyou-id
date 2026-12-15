## MODIFIED Requirements

### Requirement: RootRouter re-gates token-bearing users who never completed consent

Because consent lives only in the signup→Home transition, a user who force-quits at `ConsentScreen` (or uses the post-failure skip) holds a valid token and would otherwise reach `HomeScreen` on the next launch with consent bypassed. That bypass was deferred as benign while nothing consumed consent; the consent-gated wrappers (analytics tracker, crash gate, ads gate) have since landed, so `RootRouterScreen` SHALL now re-gate.

On launch, after the token read resolves authenticated, `RootRouterScreen` SHALL read `ConsentSnapshotStore.read()` once. When the snapshot is `null`, it SHALL route via an `onConsentPending` lambda, wired in `appEntryProvider` to `backStack.replaceAll(ConsentRoute)`, instead of `HomeRoute`. A `null` snapshot means no server-acknowledged consent is mirrored on this device. The snapshot is written only by:

- a consent submit `200` (the onboarding `ConsentViewModel` and consent settings);
- the sign-in / settings reconcile, which mirrors the account's server consent. A V2-default read is never written into an EMPTY snapshot: the server cannot tell never-confirmed defaults from confirmed ones, so a never-confirmed account stays re-gated.

Every new session (sign-in or sign-up) first clears the snapshot.

Snapshot presence is the completion flag — no separate `consent_completed_at` field SHALL be introduced. The router itself does not read the server (it has no `ConsentFlow` dependency): the server cannot distinguish never-confirmed defaults from confirmed defaults, so filling the snapshot here would silently satisfy the gate for a same-device skipper.

The rest of the routing contract:

- The re-gated `ConsentRoute` entry is the existing one (`onDone → replaceAll(HomeRoute)`), so the stack holds `[ConsentRoute]` alone and back-press cannot bypass the gate.
- An authenticated user WITH a snapshot routes to `HomeRoute` exactly as before.
- The unauthenticated branch (`GuestHomeRoute` or `SignInRoute`, `mobile-auth-signin`) never runs the consent check, and the splash/no-decision-before-read contract is unchanged.
- A post-failure skipper never wrote a snapshot and SHALL therefore be re-gated on the next launch — the skip is a non-trapping session affordance, not a durable consent waiver.

This resolves GitHub issue [#199](https://github.com/aditrioka/nearyou-id/issues/199) `mobile-analytics-consent-rootrouter-regate`.

#### Scenario: A token-bearing user without a consent snapshot is re-gated to ConsentRoute

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == true` AND a `ConsentSnapshotStore` whose `read()` returns `null`
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(ConsentRoute)` is invoked (not `HomeRoute`); the visible entry post-route is `ConsentRoute` (the `ConsentScreen` composable), from which `onDone` (a submit `200` or the post-failure skip) routes to `HomeRoute`

#### Scenario: A token-bearing user with a consent snapshot routes to Home unchanged

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == true` AND a `ConsentSnapshotStore` whose `read()` returns a persisted `ConsentSnapshot`
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(HomeRoute)` is invoked; no `ConsentRoute` is interposed

#### Scenario: An unauthenticated user is not consent-gated

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == false` (regardless of snapshot state)
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(GuestHomeRoute)` is invoked — the consent check never runs on the unauthenticated branch
