## 1. Gate before code

- [x] 1.1 Operator decisions in `design.md` § Operator decisions (2026-12-16, all as recommended)
- [x] 1.2 Re-check the preflight report; rebase on `origin/main`

## 2. Backend

- [x] 2.1 `SignupTokenPairResponse` gains `username`, filled from `SignupResult`
- [x] 2.2 Tests: `AuthWireFormatTest` pins the four keys of the sign-up body and the absence of `username` on sign-in; the sign-up route test asserts that the body's `username` equals the stored `users.username`, with and without an `invite_code`

## 3. Mobile: data

- [x] 3.1 `data/onboarding/OnboardingStore` (interface) with an Android `SharedPreferences` and an iOS `NSUserDefaults` implementation; Koin bindings; an in-memory double in `commonTest`, also bound in the iOS flow-test harness, `RootRouterScreenTest`, `ConsentScreenTest`, `DiagnosticSinkWiringTest`, `GuestFeedKoinResolutionTest` and `PremiumEntitlementKoinResolutionTest`. The Android write uses `commit()`
- [x] 3.2 `AuthApiClient`: nullable `username` on the sign-up response, passed on in `SignInApiResult.Success`
- [x] 3.3 `AuthRepository.startSession`: sign-up stores the username, sign-in removes it, both before `TokenStore.write`. The dev and staging test-login activities remove it too
- [x] 3.4 Tests (common, MockEngine): username stored before the tokens; a body without `username` is a success with an empty username; a sign-in removes another account's pending username, also before the tokens; `403`, `409`, `5xx` and a transport error write nothing
- [x] 3.5 Tests: the Android (Robolectric) and iOS (`iosTest`) stores return the value from a new instance, nothing after removal, and an empty username as empty; the Android file on disk changes before the call returns

## 4. Mockup board

- [x] 4.1 Frames 10–12: decided texts, post icons instead of initials, "min. 5 km", dots above the button, captions and tags
- [x] 4.2 Frame 13: the FAQ link; frame 16: the FAQ row; new frames 23 (username page) and 24 (FAQ); frame count and list in `dev/mockups/README.md` and `docs/11` § 2.8
- [x] 4.3 Render the changed frames and generate their measurement annexes before building

## 5. Mobile: onboarding

- [x] 5.1 Strings and icons in `:shared:resources`
- [x] 5.2 `OnboardingRoute` with serializer registration and `isAuthRoute()`; the shared "Home or onboarding" helper used by the `ConsentRoute` and `RootRoute` entries; the `OnboardingRoute` entry removes the pending username and opens Home, guarded on being on top
- [x] 5.3 `OnboardingScreen`: pager with the username page and the three slides, top row, dots, button, back handler, pane title, and the VoiceOver page announcement (`expect`/`actual`)
- [x] 5.4 Tests (common): `OnboardingRoute` and `FaqRoute` serialization round trip; `OnboardingRoute` is never captured for re-auth
- [x] 5.5 Tests (Robolectric `OnboardingScreenTest`, added to the Release-variant exclude): username page contents, no skip, no text field, no dots; empty username; contents and buttons of each slide; walking to the end; skipping; back from slide 2 to the username page; back unhandled on the username page; two quick taps on "Lanjut" with the test clock held, from the username page and from slide 2, and a double tap with animations off; swiping both ways; saved-state restore on slide 2 and in the middle of a page change; headings and pane title; pictures hidden and dots described on every slide; resolved text colours in light and dark. With real text metrics (`@GraphicsMode(NATIVE)`): 320 × 568 dp at font scale 2 overflows, keeps the button in view and scrolls to the last disclosure; a 60-character username wraps. "Back unhandled" asserts that a callback registered below the screen fires
- [x] 5.6 Tests (routing, over `appEntryProvider`): consent saved → onboarding, and → Home when nothing is pending; `consent_skip` → onboarding; cold start with a pending onboarding, without consent, without a session, and after finishing; going back from an age gate whose sign-up has just stored its session; a full sign-up through the date picker after an expired session; recreating the sign-in screen during a sign-in; a captured "Mulai" or "Lewati" click that arrives after the stack has moved on changes nothing. These go into `RootRouterScreenTest` and `ConsentScreenTest`, which the Release variants already exclude. `ConsentSourceGuardTest` pins the shared helper inside the `ConsentRoute` entry
- [x] 5.7 iOS flow test: consent → onboarding → Home, and a relaunch while pending
- [x] 5.8 Source guard: no hardcoded strings and no colour literals under `screens/onboarding/` and `screens/faq/`; no blur or radius claim in the onboarding strings

## 6. Mobile: FAQ

- [x] 6.1 `FaqRoute` and `FaqScreen`; the link on `SignInScreen` (disabled in flight, column scrollable); the row in `SettingsScreen`
- [x] 6.2 Tests (Robolectric `FaqScreenTest`, added to the Release-variant exclude): five entries in order, headings, resolved text colours in light and dark. Through the real `appEntryProvider`: the link on the sign-in screen and the row in Pengaturan open the page; it renders with an empty Koin graph, so it can neither call an API nor read the session; back returns, and a second back changes nothing; the link does nothing during a sign-in and is reachable in landscape (568 × 320 dp) with font scale 2

## 7. Docs

- [x] 7.1 `docs/03`: onboarding flow (username page, slides, resume rule), the hint's surface, the FAQ page and its entries, account recovery and separation, the chat disclosure text. `docs/11` § 2.3 names `NavigationBackHandler`
- [x] 7.2 `docs/02` (account separation, account recovery, the hint, the chat disclaimer) and `docs/06` (account recovery, chat disclosure): where each disclosure now lives. `docs/08`: what deleting the Apple ID does to the account
- [x] 7.3 At archive, refresh the Purpose text of `mobile-analytics-consent`, `mobile-age-gate`, `mobile-auth-signin`, where it names the old route; `mobile-settings` (the list of rows) and `auth-signup` (the response)

- [x] 7.4 Location notes without "±5 km" (decision 9): the two strings, the exact text in `PostCreationScreenTest`, `PostCreationFlowIosTest` and `EditProfileScreenTest`, and frames 6 and 8

## 8. Verify and ship

- [x] 8.1 Local gate on fresh containers (docs/13 §5), mobile unit tests in the three variants, iOS simulator tests and framework link
- [x] 8.2 Four-lens code review in two waves; apply fixes; update the review line in the PR body
- [x] 8.3 Local end-to-end run on Android against a local backend: a new sign-up from first launch to the home feed, closing the app on the username page and relaunching, a process kill with state restore on a slide, skipping, back, rotation, font scale 2 on a small screen, dark theme, TalkBack, animations off, the FAQ from both entry points, and a developer test login over a pending onboarding
- [x] 8.4 The same screens on the iOS simulator: Reduce Motion, the left-edge back gesture on each page, and a relaunch during onboarding (`design.md` § Verification scope). With VoiceOver on, or the accessibility notification observed in the running app, each page change posts that page's title. Found here: at the largest text size the picture of slide 3 pushed the last sentence out of view; the slide now measures whether the picture fits, rechecked on iOS and Android
- [x] 8.5 Labelled before/after images per changed screen, kept outside the repository
- [ ] 8.6 Staging: no branch deploy. The coordinating session checks the automatic deploy after the merge (one added response field, no migration, no configuration)
- [x] 8.7 Archive on the same PR
