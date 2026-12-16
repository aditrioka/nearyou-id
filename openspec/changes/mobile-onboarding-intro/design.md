## Context

Today a sign-up goes age gate → consent → Home. The generated username is never shown, `SignupService` returns it but the route drops it, and the only disclosure in the app is one line on the sign-in screen. Since `guest-global-browse` (#713) the first screen without a session is the guest Global feed, so the mockup's idea of intro slides before sign-in no longer matches how people arrive.

Two facts limited the options:

- `nearyou.id` is still a parked domain, so a web FAQ or policy page cannot carry a disclosure.
- Three claims on the mockup frames are wrong. Slide 1 says "Postingan dari orang-orang di sekitarmu", which `docs/03` § UX Copy Strategy forbids, and promises a radius choice that free users do not have. Slide 2 says locations are blurred by ±5 km; 5 km is the smallest distance shown, while the blur is 50 to 500 m (`coordinate-jitter`, `distance-rendering`).

## Goals / Non-Goals

**Goals:**

- Every new account sees its username and the three disclosures before it reaches Home, even if the app is closed halfway.
- The intro explains the feed, location privacy and chat without claiming anything the app does not do.
- The FAQ the docs refer to exists, and can be read without a session.

**Non-Goals:**

- Onboarding for existing accounts, or again after an update, a sign-in or a reinstall.
- Editing the username during onboarding.
- Analytics events.

## Cross-layer scope

| Layer | Scope |
|---|---|
| Backend | Full: `username` on the sign-up response |
| Mobile (Android + iOS) | Full: onboarding, FAQ, entry points |
| Admin | None: static content, no new entity and no operator action |

`username` is added to the sign-up response only. Every other read that returns the account already carries it.

## Operator decisions

Decided by the operator on 2026-12-16, all as recommended.

| # | Question | Decision |
|---|---|---|
| 1 | Where the slides go | After sign-up: age gate → consent → username page → 3 slides → Home. The guest feed stays the first screen |
| 2 | Who sees them | Each new account once, on the phone that signed up |
| 3 | Username page | After the consent screen. If the app is closed early, it returns there until "Mulai" or "Lewati" |
| 4 | Disclosures | On the username page under "Yang perlu kamu tahu", one button, cannot be skipped |
| 5 | FAQ | In the app, from Pengaturan and from the sign-in screen, because someone who lost their Google account cannot reach Pengaturan |
| 6 | Location hint (#204) | On slide 1 |
| 7 | Mockup text | Corrected on slides 1, 2 and 3 |

The review then found three texts that said something untrue. The operator approved the corrected texts on 2026-12-17:

| # | Text | Decision |
|---|---|---|
| 8 | Slide 2 | The text states what the app shows: "Yang terlihat di aplikasi hanya nama kota dan jarak perkiraan, paling dekat 5 km." |
| 9 | Location notes in the composer and on the edit-profile screen | Both lose "±5 km". 5 km is the smallest distance shown, not the size of the blur. This replaces the operator's earlier choice of "hingga ±5 km" for the composer, which `mobile-post-creation` pinned |
| 10 | Account loss | Losing a Google account deletes nothing, so "akun NearYouID ikut hilang" became "kamu tidak bisa masuk lagi ke akun NearYouID". That also holds for Apple, where deleting the Apple ID does delete the NearYouID account (`docs/06` § Apple S2S Notification Handling). Sign in with Apple adds that notice when it ships |

The five FAQ question headings are derived copy. The operator has seen them and had no objection.

## Decisions

### D1. One route, one pager with four pages

`OnboardingRoute` shows a `HorizontalPager` whose page 0 is the username page and pages 1–3 are the slides. The top row ("Lewati"), the dots and the button sit outside the pager, so the button stays in place from page to page.

*Alternative:* a username route followed by an intro route. Rejected: two routes, two serializer registrations and a second back rule for one linear flow. Swiping past page 0 is the same as tapping "Lanjut": the page was on screen either way.

### D2. The stored username is the "pending" flag

`OnboardingStore` holds one nullable string: the username of the new account while its onboarding is pending. It is synchronous like `ConsentSnapshotStore`, because the route is chosen inside a navigation callback. Android uses `SharedPreferences`, iOS uses `NSUserDefaults`.

`AuthRepository.startSession` is the only place in a release build that starts a session, so it is the only place that writes the flag: sign-up stores the new username, sign-in removes whatever is there. The two debug test-login activities store tokens themselves, so they remove it too. The write is on disk before the tokens are stored (`commit()`, as with the consent mirror), so a process death in between cannot leave a session without its flag, or with another account's. No account id needs to be stored beside it.

*Alternative:* key the flag by the token's `sub`, so the same account would resume after a sign-out. Rejected: decision 2 says a sign-in does not show onboarding.

### D3. One helper decides between Home and onboarding

The consent screen's exit and the cold start both open `OnboardingRoute` when the flag is set and `HomeRoute` otherwise, through one function in `AppEntryProvider.kt`. Consent comes first when both are missing. `RootRouterScreen` keeps its callbacks and stays unaware of onboarding. A sign-in keeps going straight to the restored destination, because it has just removed the flag.

### D4. `username` is optional for the client

A decode failure on a `201` would be shown as a network error, and the retry would then hit `409 user_exists`. The client therefore reads `username` as nullable. When it is missing, the flag is stored as an empty string, and the page shows the disclosures without the username lines.

### D5. No ViewModel

The onboarding screen's only state is the pager position, which is saveable. The username comes from the store and cannot change while the screen is open. The FAQ page is static. A ViewModel would hold nothing (`docs/11` § 2.2 asks for one when there is screen-level state). The flag is removed in the route's entry, next to the navigation, as `PendingReturnDestination` already is.

### D6. Back goes to the previous page

A `NavigationBackHandler` (already on the classpath through Navigation 3, and the API `docs/11` § 2.3 asks for) is enabled from page 1 on. On the username page it is off and `OnboardingRoute` is the only entry, so back leaves the app and onboarding stays pending. This is the first use of the handler in the app. `docs/11` § 2.3 names `NavigationEventHandler`, the lower-level API of the same library, so this PR adds `NavigationBackHandler` to that line.

The button, "Lewati" and back act on the lower of the current and the settled page. On the way forward that is the page that has settled, not the one being animated to. The button also ignores taps while a page change runs, and for at least the length of a double tap: with animations off the page settles before the second tap lands. A double tap on "Lanjut" therefore never skips a page or reaches "Mulai".

### D7. Reduced motion needs no app code

Page changes use `animateScrollToPage`. Compose scales animations by the system setting on both platforms (the animator duration scale on Android, Reduce Motion on iOS), so the pages then change at once. Checked on a device, not assumed.

### D8. Mockup changes

The board stays the visual reference, so it is edited in the same PR: the text of frames 10–12 as decided, their dots moved above the button (they would otherwise slide away with the page), their captions, the FAQ link in frame 13, the FAQ row in frame 16, and two new frames for the username page and the FAQ.

### D9. VoiceOver gets its own page announcement

Compose on iOS ignores `paneTitle`, so a page change would be silent there. A small `expect`/`actual` posts `UIAccessibilityPageScrolledNotification` with the new page's title on iOS and does nothing on Android, where the pane title is announced by the system.

### D10. The FAQ link cannot disturb a sign-in

The sign-in result navigates only while `SignInRoute` is on top. The link is therefore disabled while a sign-in is in flight, like the appeal entry. The sign-in column also becomes scrollable, because its new last item would be cut off on a small screen with large text.

### Standards conformance

Navigation 3 with serializable parameterless keys (`docs/11` § 2.3), an interface with one implementation per platform bound in Koin (§ 2.5), strings through Compose Multiplatform Resources, tokens from `NearYouTheme`. No new pattern and no deviation from the Pattern Registry.

## Risks / Trade-offs

- **A lost `201`.** If the sign-up succeeds but the response never arrives, the retry gets `409` and the user signs in instead. That sign-in does not show onboarding. The username is on the profile and the disclosures are in the FAQ. → Accepted: rare, and fixing it would need a server-side flag.
- **A session that ends during onboarding.** The next sign-in removes the flag, so the rest is not shown. → Accepted for the same reason; it needs a revoked token or 30 days away.
- **Longer sign-up.** One mandatory page plus slides that take one tap to skip. → Decided by the operator.
- **Disclosure text goes stale** if recovery or encryption changes. → The same strings serve the onboarding page and the FAQ, so one edit fixes both.

## Verification scope

The standing rule for the staging push is Android only on devices. For this change the coordinating session also asked for the iOS simulator: Reduce Motion, VoiceOver's notification, the edge-back gesture beside a pager, and a relaunch during onboarding behave differently per platform and have no other check.

## Migration Plan

The backend field is additive. The staging deploy happens on merge, before any new app build is installed. An older app ignores the field, and a new app on an older backend shows the page without the username. Rollback is a plain revert.

## Open Questions

None.
