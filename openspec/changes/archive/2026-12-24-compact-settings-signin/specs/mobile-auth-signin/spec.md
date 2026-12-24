## MODIFIED Requirements

### Requirement: SignInScreen renders Google Sign-In entry point

The mobile app SHALL ship a composable `SignInScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/SignInScreen.kt`), mapped from the `SignInRoute` `NavKey` by the `entryProvider`, that renders the sign-in surface. The screen SHALL display: (a) the shared 48 dp top bar (`mobile-design-system` § "One 48 dp top bar for every screen") with the brand logo centered, via `painterResource(Res.drawable.logo_brand_{light,dark})` (theme-aware per `isSystemInDarkTheme()`), and below it the headline `stringResource(Res.string.onboarding_nearby_title)` ("Lihat yang terjadi di sekitarmu"), a heading, starting at the left edge of the content and centered in the height above the buttons. The screen renders no "Masuk ke NearYouID" title; the `signin_screen_title` string REMAINS in the `:shared:resources` catalog (retained-in-catalog pattern) but is not rendered by this screen; (b) a primary call-to-action button consumed via `stringResource(Res.string.cta_signin_google)`; (c) a footnote consumed via `stringResource(Res.string.account_separation_disclosure)`; (d) below the footnote, a text button "Pertanyaan umum" that opens `FaqRoute` on top of this screen (`mobile-faq`), so that someone who cannot sign in can still read it. The link SHALL be disabled while a sign-in is in flight, because the result navigates from this screen and needs it on top. The button, the footnote and the link SHALL stand together at the bottom of the screen, in this order; a session notice, an error and the appeal entry, when there are any, stand directly above the button. The content SHALL scroll vertically when it does not fit, so the link stays reachable on a small screen with large text. No hardcoded UI string literals SHALL appear in the screen source.

When the screen sits on top of another entry (opened from the guest home, `mobile-guest-browse`), it SHALL also show the shared `BackNavigationIcon` in the top bar, which pops back to that entry. The other content SHALL NOT move when that control goes away. When it is the only entry (after sign-out, an expired session, or the age-gate exit), no back control is shown. Going back while a sign-in is in flight cancels it. If the session was already stored by then, the guest home hands over to the signed-in app (`mobile-guest-browse` § "The guest home never shows for a stored session"). In the same way, when this screen comes to the top with a session already stored, because the user went back from an age gate whose sign-up had just succeeded, it SHALL hand over to `RootRoute` (`mobile-onboarding` § "Going back just after the account was created").

#### Scenario: Initial render shows the Google Sign-In CTA

- **WHEN** a `commonTest` runs `runComposeUiTest { setContent { NearYouTheme { SignInScreen(...) } } }` against a fresh composition with no in-flight auth state
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.cta_signin_google)` (i.e., "Masuk dengan Google") AND the node is clickable

#### Scenario: Initial render shows the disclosure and no screen title

- **WHEN** `SignInScreen` is composed
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.account_separation_disclosure)` AND contains NO node whose text matches the runtime value of `stringResource(Res.string.signin_screen_title)`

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

#### Scenario: Headline above, buttons at the bottom

- **GIVEN** a 411 × 914 dp screen at font scale 1.0 and no notice or error
- **WHEN** `SignInScreen` is shown
- **THEN** the headline is completely above "Masuk dengan Google" AND the FAQ link ends less than 48 dp above the bottom of the screen AND nothing scrolls

#### Scenario: An error stands above the button

- **WHEN** a sign-in ends without a network connection
- **THEN** the error is shown between the headline and the button AND the button reads "Coba lagi"
