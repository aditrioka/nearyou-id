## 1. Gate before code

- [x] 1.1 Operator decisions in `design.md` § Operator decisions (2026-12-16, all as recommended)
- [ ] 1.2 Re-check the preflight report; rebase on `origin/main`

## 2. Backend

- [ ] 2.1 `SignupTokenPairResponse` gains `username`, filled from `SignupResult`
- [ ] 2.2 Tests: `AuthWireFormatTest` pins the four keys of the sign-up body and the absence of `username` on sign-in; the sign-up route test asserts that the body's `username` equals the stored `users.username`, with and without an `invite_code`

## 3. Mobile: data

- [ ] 3.1 `data/onboarding/OnboardingStore` (interface) with an Android `SharedPreferences` and an iOS `NSUserDefaults` implementation; Koin bindings; an in-memory double in `commonTest`, also bound in the shared flow-test harness
- [ ] 3.2 `AuthApiClient`: nullable `username` on the sign-up response, passed on in `SignInApiResult.Success`
- [ ] 3.3 `AuthRepository.startSession`: sign-up stores the username, sign-in removes it, both before `TokenStore.write`
- [ ] 3.4 Tests (common, MockEngine): username stored before the tokens; a body without `username` is a success with an empty username; a sign-in removes another account's pending username; `403`, `409`, `5xx` and a transport error write nothing
- [ ] 3.5 Tests: the Android (Robolectric) and iOS (`iosTest`) stores return the value from a new instance and nothing after removal

## 4. Mockup board

- [ ] 4.1 Frames 10–12: decided texts, post icons instead of initials, "min. 5 km", dots above the button, captions and tags
- [ ] 4.2 Frame 13: the FAQ link; frame 16: the FAQ row; new frames 23 (username page) and 24 (FAQ); frame count and list in `dev/mockups/README.md` and `docs/11` § 2.8
- [ ] 4.3 Render the changed frames and generate their measurement annexes before building

## 5. Mobile: onboarding

- [ ] 5.1 Strings and icons in `:shared:resources`
- [ ] 5.2 `OnboardingRoute` with serializer registration and `isAuthRoute()`; the shared "Home or onboarding" helper used by the `ConsentRoute` and `RootRoute` entries; the `OnboardingRoute` entry removes the pending username and opens Home, guarded on being on top
- [ ] 5.3 `OnboardingScreen`: pager with the username page and the three slides, top row, dots, button, back handler, pane title
- [ ] 5.4 Tests (common): `OnboardingRoute` and `FaqRoute` serialization round trip; `OnboardingRoute` is never captured for re-auth
- [ ] 5.5 Tests (Robolectric `OnboardingScreenTest`, added to the Release-variant exclude): username page contents, no skip, no text field, no dots; empty username; contents and buttons of each slide; walking to the end; skipping; back from slide 2 to the username page; back unhandled on the username page; swiping both ways; saved-state restore on slide 2; 320 × 568 dp at font scale 2; headings and pane title; sample chat hidden and dots described; light and dark
- [ ] 5.6 Tests (routing, over `appEntryProvider`): consent saved → onboarding, and → Home when nothing is pending; `consent_skip` → onboarding; cold start with a pending onboarding, without consent, and after finishing; "Mulai" tapped twice leaves one `HomeRoute`
- [ ] 5.7 iOS flow test: consent → onboarding → Home, and a relaunch while pending
- [ ] 5.8 Source guard: no hardcoded strings and no colour literals under `screens/onboarding/` and `screens/faq/`

## 6. Mobile: FAQ

- [ ] 6.1 `FaqRoute` and `FaqScreen`; the link on `SignInScreen`; the row in `SettingsScreen`
- [ ] 6.2 Tests (Robolectric `FaqScreenTest`, added to the Release-variant exclude): five entries in order, headings, back control, light and dark; the link on the sign-in screen and the row in Pengaturan open the page; opening it without a session sends no request and back returns to the sign-in screen

## 7. Docs

- [ ] 7.1 `docs/03`: onboarding flow (username page, slides, resume rule), the hint's surface, the FAQ page and its entries, account recovery and separation, the chat disclosure text
- [ ] 7.2 `docs/02` (account separation, account recovery, the hint, the chat disclaimer) and `docs/06` (account recovery, chat disclosure): where each disclosure now lives
- [ ] 7.3 At archive, refresh the Purpose text of `mobile-analytics-consent`, `mobile-age-gate`, `mobile-auth-signin` and `mobile-settings` where it names the old route

## 8. Verify and ship

- [ ] 8.1 Local gate on fresh containers (docs/13 §5), mobile unit tests in the three variants, iOS simulator tests and framework link
- [ ] 8.2 Four-lens code review in two waves; apply fixes; update the review line in the PR body
- [ ] 8.3 Local end-to-end run on Android against a local backend: a new sign-up from first launch to the home feed, closing the app on the username page and relaunching, skipping, back, rotation, font scale 2 on a small screen, dark theme, TalkBack, animations off, the FAQ from both entry points
- [ ] 8.4 The same screens on the iOS simulator, with Reduce Motion
- [ ] 8.5 Labelled before/after images per changed screen, kept outside the repository
- [ ] 8.6 Staging: ask the operator whether to smoke a branch deploy before the merge, or the automatic deploy after it (one added response field, no migration, no configuration)
- [ ] 8.7 Archive on the same PR
