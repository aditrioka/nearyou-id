## 1. Loading text (spec `mobile-design-system`, `mobile-post-detail`, design D1)

- [x] 1.1 Source-scan test: `timeline_loading` is used only by the posts lists (fails first); `PostDetailScreenTest` expects the neutral text.
- [x] 1.2 Six screens use `Res.string.loading`; the comments in `strings.xml` and `PostDetailUiState` follow.

## 2. Large text (specs `mobile-profile`, `mobile-follow-lists`, `mobile-notifications-list`, design D2, D3, D4)

- [x] 2.1 Native-metrics tests at font scale 2.0 on 320 dp: the stat labels and counts are whole on one line at one size, the joined date is one line; unchanged at 1.0 (fail first).
- [x] 2.2 `ProfileHeader`: shared sizes and the `FlowRow`.
- [x] 2.2a Found on the emulator: the Premium badge squeezed the name to one letter per line at 200%. Test (fails first), the badge wraps below.
- [x] 2.3 `FollowToggle`: test that the label fits inside the button at the largest scale and the button is 34 dp at 1.0 (fails first); the height follows the font scale.
- [x] 2.3a From the review: the post header's follow toggle is the same button, so `mobile-post-detail` gets the new height rule.
- [x] 2.4 `NotificationsScreen` header: test that the title is one line at the largest scale and shares a line with the action at 1.0 (fails first); the `FlowRow`. From the review: the title keeps its place when the action wraps (fails first).

## 3. Sideways swipe (spec `mobile-home-tab-host`, design D5)

- [x] 3.1 `AppShellScreenTest`: a sideways swipe on a Notifikasi row opens nothing, a tap still does (fails first); the feed pager still swipes.
- [x] 3.2 `AppShellScreen`: a sideways swipe on the section area is no tap (`Modifier.sidewaysSwipeIsNoTap`).
- [x] 3.3 Found on the simulator: the first version stopped slanted scrolling. `AppShellScreenTest`: an arc that starts sideways scrolls the list and opens nothing (fails on the first version).
- [x] 3.4 From the review: a swipe that returns to where it began is no tap either, and the guest feed uses the same modifier. `AppShellScreenTest`, `GuestHomeScreenTest` (fail first).

## 4. iPhone permission (specs `mobile-fcm-token-registration`, `mobile-chat`, design D6)

- [x] 4.1 `FcmPushSourceGuardTest`: the iOS provider contains no `requestAuthorization` (fails first). `iosTest`: with the permission undecided or denied, `currentToken()` is `null` and nothing is requested.
- [x] 4.2 `IosFcmTokenProvider` reads `NotificationPermissionController.status()`; `PlatformModule` passes it.
- [x] 4.3 `ChatThreadScreenTest`: allowing registers the token, refusing does not (fails first); `ChatThreadScreen`.
- [x] 4.4 `AppShellScreenTest`: a resume asks again after `NoTokenAvailable`, and not after `Registered` (fails first); `AppShellScreen`.
- [x] 4.4a From the review: a resume during a running registration starts no second one (fails first).
- [x] 4.5 `docs/03` § Notification Permission.
- [x] 4.6 From the hub's review: iOS skips the rationale, so "Tutup" cannot leave the user without a switch. Checked first on the simulator (no Notifications row before the app asks). `ChatThreadScreenTest` (fails first), an `iosTest` for the iOS value; `NotificationPermissionController.asksWithoutRationale`, `ChatThreadScreen`.

## 5. Texts

- [x] 5.1 KDoc in `NotificationsApiClient`; the Purpose texts of `mobile-notifications-list` and `mobile-fcm-token-registration`.

- [x] 5.2 From the review: `docs/09` on the iOS push library, the KDoc of `FcmTokenRegistrar`, `NotificationPermissionController` and the iOS one-shot.

## 6. Gates and verification

- [x] 6.1 `ktlintCheck detekt :lint:detekt-rules:test`, `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest`.
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 6.3 Android emulator on a local backend with synthetic users: the loading texts, the profile header, the member list and Notifikasi at normal and largest text size on 320 dp, a sideways swipe on a row, slanted scrolling in Notifikasi, Pesan and Profil, the permission prompt in a thread.
- [x] 6.4 iPhone simulator: the same, and on a fresh install no prompt at sign-in, the prompt at the first chat message, no crash after allowing.
- [x] 6.5 Before and after pictures (session-only, never committed); one general review pass; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
