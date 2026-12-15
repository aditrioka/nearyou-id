## MODIFIED Requirements

### Requirement: SignInScreen renders Google Sign-In entry point

The mobile app SHALL ship a composable `SignInScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/SignInScreen.kt`), mapped from the `SignInRoute` `NavKey` by the `entryProvider`, that renders the sign-in surface. The screen SHALL display: (a) the brand logo via `painterResource(Res.drawable.logo_brand_{light,dark})` (theme-aware per `isSystemInDarkTheme()` consistent with [`HomeScreen`](../../../../mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt)), rendered large (96dp per mockup frame 13) as the screen's sole header — as of `mobile-mockup-visual-conformance` the screen renders NO text title (mockup frame 13: "Logo brand tanpa teks"); the `signin_screen_title` string REMAINS in the `:shared:resources` catalog (retained-in-catalog pattern) but is not rendered by this screen; (b) a primary call-to-action button consumed via `stringResource(Res.string.cta_signin_google)`; (c) a footnote consumed via `stringResource(Res.string.account_separation_disclosure)`. No hardcoded UI string literals SHALL appear in the screen source.

When the screen sits on top of another entry (opened from the guest home, `mobile-guest-browse`), it SHALL also show the shared `BackNavigationIcon` at the top start, which pops back to that entry. When it is the only entry (after sign-out, an expired session, or the age-gate exit), no back control is shown. Going back while a sign-in is in flight cancels it. If the session was already stored by then, the guest home hands over to the signed-in app (`mobile-guest-browse` § "The guest home never shows for a stored session").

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

#### Scenario: No back control as the only entry

- **GIVEN** the back stack `[SignInRoute]`
- **THEN** no back control is rendered

### Requirement: RootRouterScreen routes based on token presence

The navigation back stack SHALL be seeded with `RootRoute` as its start destination; `RootRoute` maps (via the `entryProvider`) to the `RootRouterScreen` composable (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/RootRouterScreen.kt`). On first composition, `RootRouterScreen` SHALL read `SecureTokenStore.read()` once (in a `LaunchedEffect`-suspended scope, via `AuthRepository.isAuthenticated()`) and route via `backStack.replaceAll(...)` (the clear-and-set back-stack operation):

- If `read()` returns a non-null `TokenPair`, replace-all with `HomeRoute` — unless the device holds no consent snapshot (`ConsentSnapshotStore.read() == null`), in which case the consent re-gate interposes `ConsentRoute` instead (owned by `mobile-analytics-consent` § "RootRouter re-gates token-bearing users who never completed consent"). **The token gate itself remains PRESENCE-only** — it does NOT compare `accessExpiresAtEpochMillis` against the current time. Whether the persisted access token is still fresh or already expired is decided lazily, downstream, by the Ktor `Auth` plugin: `loadTokens` attaches the persisted access token, and on the first authenticated `401` `refreshTokens` exchanges the refresh token for a new pair (or, on refresh failure, `SessionInvalidator` clears the store + re-routes to `SignInRoute`). The stored `accessExpiresAtEpochMillis` is retained on the `TokenPair` for a future pre-emptive-refresh optimization in `loadTokens`, but is intentionally NOT a routing gate (the project cannot cheaply know the refresh-token's own expiry client-side, so "a `TokenPair` exists" is the routing signal and the backend is the authority on refresh-token validity).
- If `read()` returns `null`, replace-all with `GuestHomeRoute`, or with `SignInRoute` when a sign-up was refused on this device (`mobile-guest-browse` § "A refused sign-up closes guest browsing on the device"). This is the cold-start rule only: sign-out, a terminal session expiry and the age-gate exit still replace-all with `SignInRoute`.

While the `read()` is in-flight, the screen SHALL render a splash composition (brand logo centered + `CircularProgressIndicator`); no token-bearing decisions are made before the read completes.

#### Scenario: Token present routes to HomeScreen

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-X", "rt-Y", <future-epoch-millis>)` AND `ConsentSnapshotStore.read()` returns a persisted snapshot (consent was completed on this device)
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

- **GIVEN** `SecureTokenStore.read()` returns `TokenPair("at-X", "rt-Y", accessExpiresAtEpochMillis = now + 1)` (one millisecond in the future) AND a consent snapshot is present
- **WHEN** `RootRouterScreen` is composed
- **THEN** the routing decision is `HomeRoute` — the router gates on token PRESENCE (non-null `TokenPair`), NOT on the expiry comparison; a fresh access token simply means the Ktor `Auth` plugin won't need to refresh on the first authenticated call

#### Scenario: Persisted TokenPair with an already-expired access token still routes to HomeScreen

- **GIVEN** `SecureTokenStore.read()` returns `TokenPair("at-X", "rt-Y", accessExpiresAtEpochMillis = now)` (epoch equals current time, i.e. the access token is at/past expiry) AND a consent snapshot is present
- **WHEN** `RootRouterScreen` is composed
- **THEN** the routing decision is still `HomeRoute` — the presence-only gate does NOT distinguish fresh from expired access tokens; `RootRouterScreen` does NOT compare the expiry or pre-emptively refresh. The Ktor `Auth` plugin refreshes lazily on the first authenticated request (or, on refresh failure, `SessionInvalidator` clears the store + re-routes to `SignInRoute`). This is why both the `now + 1` and `now` cases route identically: routing is presence-driven, expiry handling is the Auth plugin's concern.

#### Scenario: Post-Banned process restart routes to the guest home with token cleared

- **GIVEN** a previous flow ended in `SignInOutcome.Banned` AND no token was persisted (per the `Banned` scenario, `SecureTokenStore.write` is NOT called) AND the user kills the app
- **WHEN** the app relaunches with `RootRoute` as the seeded start destination
- **THEN** `SecureTokenStore.read()` returns `null` AND the routing decision is `GuestHomeRoute`; the previous `Banned` UI state is NOT restored across process death (which is correct — the Banned state is composition-local; the user MUST re-attempt sign-in from the guest home to get the up-to-date banned status from the backend)

### Requirement: Involuntary logout shows a session-expired notice on SignInScreen

When the app routes to `SignInScreen` because of an **involuntary** session invalidation (terminal 401), the screen SHALL display a session-expired notice sourced from CMP Resources (a new key, e.g. `signin_session_expired` = "Sesi kamu berakhir. Masuk lagi untuk lanjut."). The notice MUST be distinct from the connectivity-error string (`signin_error_network`) and MUST NOT appear when the user opens the screen from the guest home. All copy via `stringResource` — no hardcoded UI text (per the mobile-strings invariant). The involuntary-entry signal SHALL be carried to the screen without persistence (a NavKey argument or the in-memory re-auth holder), not inferred from token state alone.

#### Scenario: involuntary re-route renders the session-expired notice
- **GIVEN** `SignInScreen` is entered via a terminal-401 re-route
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_session_expired)` AND does NOT contain `stringResource(Res.string.signin_error_network)`

#### Scenario: opening sign-in from the guest home shows no session-expired notice
- **GIVEN** `SignInScreen` is opened from the guest home (not via an involuntary re-route), including when an earlier involuntary re-route in the same process ended without a sign-in
- **THEN** the session-expired notice is NOT rendered

#### Scenario: no hardcoded session-expired string in source
- **WHEN** scanning `SignInScreen` source (comments stripped)
- **THEN** the session-expired copy appears only via `stringResource(Res.string.signin_session_expired)`, with no inline string literal
