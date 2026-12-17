## MODIFIED Requirements

### Requirement: SignInScreen renders Google Sign-In entry point

The mobile app SHALL ship a composable `SignInScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/SignInScreen.kt`), mapped from the `SignInRoute` `NavKey` by the `entryProvider`, that renders the sign-in surface. The screen SHALL display: (a) the brand logo via `painterResource(Res.drawable.logo_brand_{light,dark})` (theme-aware per `isSystemInDarkTheme()` consistent with [`HomeScreen`](../../../../mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt)), rendered large (96dp per mockup frame 13) as the screen's sole header — as of `mobile-mockup-visual-conformance` the screen renders NO text title (mockup frame 13: "Logo brand tanpa teks"); the `signin_screen_title` string REMAINS in the `:shared:resources` catalog (retained-in-catalog pattern) but is not rendered by this screen; (b) a primary call-to-action button consumed via `stringResource(Res.string.cta_signin_google)`; (c) a footnote consumed via `stringResource(Res.string.account_separation_disclosure)`; (d) below the footnote, a text button "Pertanyaan umum" that opens `FaqRoute` on top of this screen (`mobile-faq`), so that someone who cannot sign in can still read it. The link SHALL be disabled while a sign-in is in flight, because the result navigates from this screen and needs it on top. The content SHALL scroll vertically when it does not fit, so the link stays reachable on a small screen with large text. No hardcoded UI string literals SHALL appear in the screen source.

When the screen sits on top of another entry (opened from the guest home, `mobile-guest-browse`), it SHALL also show the shared `BackNavigationIcon` at the top start, which pops back to that entry. When it is the only entry (after sign-out, an expired session, or the age-gate exit), no back control is shown. Going back while a sign-in is in flight cancels it. If the session was already stored by then, the guest home hands over to the signed-in app (`mobile-guest-browse` § "The guest home never shows for a stored session"). In the same way, when this screen comes to the top with a session already stored, because the user went back from an age gate whose sign-up had just succeeded, it SHALL hand over to `RootRoute` (`mobile-onboarding` § "Going back just after the account was created").

#### Scenario: Initial render shows the Google Sign-In CTA

- **WHEN** a `commonTest` runs `runComposeUiTest { setContent { NearYouTheme { SignInScreen(...) } } }` against a fresh composition with no in-flight auth state
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.cta_signin_google)` (i.e., "Masuk dengan Google") AND the node is clickable

#### Scenario: Initial render shows the disclosure and no screen title

- **WHEN** `SignInScreen` is composed
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.account_separation_disclosure)` AND contains NO node whose text matches the runtime value of `stringResource(Res.string.signin_screen_title)` (the title is no longer rendered per mockup frame 13)

#### Scenario: signin_screen_title is retained in the shared catalog

- **WHEN** inspecting `shared/resources/src/commonMain/composeResources/values/strings.xml` and `SharedStringsCatalogTest`
- **THEN** the `<string name="signin_screen_title">` entry still exists with its shipped value `"Masuk ke NearYouID"` AND the catalog test still references its accessor (removal from the rendered surface does not remove the string from the catalog)

#### Scenario: No hardcoded UI strings in SignInScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/SignInScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)` (Compose Multiplatform Resources accessor); zero literal string arguments appear in such call sites

#### Scenario: SignInScreen brand logo swaps on system-theme change at recomposition

- **GIVEN** `SignInScreen` is composed in light mode (`isSystemInDarkTheme() == false`) — the rendered brand logo node uses `Res.drawable.logo_brand_light`
- **WHEN** the system theme is toggled to dark mode AND the screen is recomposed
- **THEN** the rendered brand logo node uses `Res.drawable.logo_brand_dark` (no crash, no stale-logo retention); recomposition is triggered automatically because `isSystemInDarkTheme()` is observable Compose state

#### Scenario: Back control when opened from the guest home

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute]`
- **WHEN** the user taps the back control
- **THEN** `SignInRoute` is popped and the guest home is shown

#### Scenario: Recreating the screen during a sign-in does not interrupt it

- **GIVEN** a sign-in that has stored its session but has not finished
- **WHEN** the screen is recreated (rotation, theme or font-size change)
- **THEN** the sign-in screen stays, AND when the sign-in finishes it navigates as usual

#### Scenario: No back control as the only entry

- **GIVEN** the back stack `[SignInRoute]`
- **THEN** no back control is rendered

#### Scenario: The FAQ opens from the sign-in screen

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute]`
- **WHEN** the user taps "Pertanyaan umum"
- **THEN** `FaqRoute` is on top of `SignInRoute`

#### Scenario: The FAQ link is disabled during a sign-in

- **GIVEN** a sign-in in flight
- **WHEN** the user taps "Pertanyaan umum"
- **THEN** nothing is pushed, and the link works again once the sign-in has ended without navigating

#### Scenario: The FAQ link stays reachable on a small screen

- **GIVEN** a 568 × 320 dp (landscape) window at font scale 2 with the session-expired notice shown
- **WHEN** the user scrolls to "Pertanyaan umum"
- **THEN** the whole link is displayed and opens `FaqRoute`

### Requirement: Post-re-auth destination preservation

After an involuntary session invalidation, the app SHALL capture the user's current destination **before** re-routing to `SignInScreen`, and on a successful re-authentication SHALL return the user to that captured destination rather than `HomeRoute` — except when the captured destination is itself an auth/sign-in route, in which case it SHALL fall back to `HomeRoute`. The captured destination SHALL be held **in memory only** (a Koin `single` holder mirroring the existing `PendingSignupIdentity` pattern — never persisted, never placed on a NavKey) and SHALL be cleared once consumed. Creating an account SHALL clear it too: it belongs to the session that expired, not to the new account. A restored destination that needs fresh data re-fetches on mount.

#### Scenario: destination restored after involuntary re-auth
- **GIVEN** the user was on a non-auth destination when an involuntary terminal-401 occurred AND the destination was captured before the re-route
- **WHEN** the user re-authenticates successfully
- **THEN** the app navigates to the captured destination (not `HomeRoute`) AND the captured destination is cleared

#### Scenario: captured auth route falls back to Home
- **GIVEN** the captured destination is an auth/sign-in route
- **WHEN** re-authentication succeeds
- **THEN** the app navigates to `HomeRoute` (it does not restore into the auth flow)

#### Scenario: captured destination is in-memory only
- **WHEN** inspecting the destination-capture holder
- **THEN** it is an in-memory Koin `single` (mirroring `PendingSignupIdentity`) that is not persisted to disk and is not carried on a NavKey

#### Scenario: a new account does not inherit the destination
- **GIVEN** a session expired and its destination was captured
- **WHEN** the user creates an account from the sign-in screen instead of signing in again
- **THEN** the captured destination and the session-expired mark are cleared

### Requirement: RootRouterScreen routes based on token presence

The navigation back stack SHALL be seeded with `RootRoute` as its start destination; `RootRoute` maps (via the `entryProvider`) to the `RootRouterScreen` composable (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/RootRouterScreen.kt`). On first composition, `RootRouterScreen` SHALL read `SecureTokenStore.read()` once (in a `LaunchedEffect`-suspended scope, via `AuthRepository.isAuthenticated()`) and route via `backStack.replaceAll(...)` (the clear-and-set back-stack operation):

- If `read()` returns a non-null `TokenPair`, replace-all with `HomeRoute` — unless the device holds no consent snapshot (`ConsentSnapshotStore.read() == null`), in which case the consent re-gate interposes `ConsentRoute` instead (owned by `mobile-analytics-consent` § "RootRouter re-gates token-bearing users who never completed consent"), or, with a consent snapshot present, an onboarding is pending on the device, in which case `OnboardingRoute` is opened instead (`mobile-onboarding` § "Onboarding runs once after a sign-up, on the device that signed up"). **The token gate itself remains PRESENCE-only** — it does NOT compare `accessExpiresAtEpochMillis` against the current time. Whether the persisted access token is still fresh or already expired is decided lazily, downstream, by the Ktor `Auth` plugin: `loadTokens` attaches the persisted access token, and on the first authenticated `401` `refreshTokens` exchanges the refresh token for a new pair (or, on refresh failure, `SessionInvalidator` clears the store + re-routes to `SignInRoute`). The stored `accessExpiresAtEpochMillis` is retained on the `TokenPair` for a future pre-emptive-refresh optimization in `loadTokens`, but is intentionally NOT a routing gate (the project cannot cheaply know the refresh-token's own expiry client-side, so "a `TokenPair` exists" is the routing signal and the backend is the authority on refresh-token validity).
- If `read()` returns `null`, replace-all with `GuestHomeRoute`, or with `SignInRoute` when a sign-up was refused on this device (`mobile-guest-browse` § "A refused sign-up closes guest browsing on the device"). This is the cold-start rule only: sign-out, a terminal session expiry and the age-gate exit still replace-all with `SignInRoute`.

While the `read()` is in-flight, the screen SHALL render a splash composition (brand logo centered + `CircularProgressIndicator`); no token-bearing decisions are made before the read completes.

#### Scenario: Token present routes to HomeScreen

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-X", "rt-Y", <future-epoch-millis>)` AND `ConsentSnapshotStore.read()` returns a persisted snapshot (consent was completed on this device) AND no onboarding is pending
- **WHEN** the app launches with `RootRoute` as the seeded start destination
- **THEN** the in-flight read completes, AND `backStack.replaceAll(HomeRoute)` is invoked; the visible entry post-route is `HomeRoute` (the `HomeScreen` composable)

#### Scenario: Token absent routes to the guest home

- **GIVEN** `SecureTokenStore.read()` returns `null` AND no refused sign-up on this device
- **WHEN** the app launches with `RootRoute` as the seeded start destination
- **THEN** `backStack.replaceAll(GuestHomeRoute)` is invoked; the visible entry post-route is `GuestHomeRoute` (the `GuestHomeScreen` composable)

#### Scenario: Splash composition renders while token check is in-flight

- **GIVEN** a `SecureTokenStore` test stub that suspends indefinitely on `read()`
- **WHEN** `RootRouterScreen` is composed
- **THEN** the rendered tree contains the brand logo node AND a `CircularProgressIndicator`; the screen does NOT make a routing decision (the back stack is unchanged — still `[RootRoute]`)

#### Scenario: Persisted TokenPair with a still-fresh access token routes to HomeScreen

- **GIVEN** `SecureTokenStore.read()` returns `TokenPair("at-X", "rt-Y", accessExpiresAtEpochMillis = now + 1)` (one millisecond in the future) AND a consent snapshot is present AND no onboarding is pending
- **WHEN** `RootRouterScreen` is composed
- **THEN** the routing decision is `HomeRoute` — the router gates on token PRESENCE (non-null `TokenPair`), NOT on the expiry comparison; a fresh access token simply means the Ktor `Auth` plugin won't need to refresh on the first authenticated call

#### Scenario: Persisted TokenPair with an already-expired access token still routes to HomeScreen

- **GIVEN** `SecureTokenStore.read()` returns `TokenPair("at-X", "rt-Y", accessExpiresAtEpochMillis = now)` (epoch equals current time, i.e. the access token is at/past expiry) AND a consent snapshot is present AND no onboarding is pending
- **WHEN** `RootRouterScreen` is composed
- **THEN** the routing decision is still `HomeRoute` — the presence-only gate does NOT distinguish fresh from expired access tokens; `RootRouterScreen` does NOT compare the expiry or pre-emptively refresh. The Ktor `Auth` plugin refreshes lazily on the first authenticated request (or, on refresh failure, `SessionInvalidator` clears the store + re-routes to `SignInRoute`). This is why both the `now + 1` and `now` cases route identically: routing is presence-driven, expiry handling is the Auth plugin's concern.

#### Scenario: Post-Banned process restart routes to the guest home with token cleared

- **GIVEN** a previous flow ended in `SignInOutcome.Banned` AND no token was persisted (per the `Banned` scenario, `SecureTokenStore.write` is NOT called) AND the user kills the app
- **WHEN** the app relaunches with `RootRoute` as the seeded start destination
- **THEN** `SecureTokenStore.read()` returns `null` AND the routing decision is `GuestHomeRoute`; the previous `Banned` UI state is NOT restored across process death (which is correct — the Banned state is composition-local; the user MUST re-attempt sign-in from the guest home to get the up-to-date banned status from the backend)
