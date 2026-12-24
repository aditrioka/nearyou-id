## 1. Loading text (spec `mobile-design-system`, `mobile-post-detail`, design D1)

- [ ] 1.1 Source-scan test: `timeline_loading` is used only by the posts lists (fails first); `PostDetailScreenTest` expects the neutral text.
- [ ] 1.2 Six screens use `Res.string.loading`; the comments in `strings.xml` and `PostDetailUiState` follow.

## 2. Large text (specs `mobile-profile`, `mobile-follow-lists`, `mobile-notifications-list`, design D2, D3, D4)

- [ ] 2.1 Native-metrics tests at font scale 2.0 on 320 dp: the stat labels and counts are whole on one line at one size, the joined date is one line; unchanged at 1.0 (fail first).
- [ ] 2.2 `ProfileHeader`: shared sizes and the `FlowRow`.
- [ ] 2.3 `FollowToggle`: test that the label fits inside the button at the largest scale and the button is 34 dp at 1.0 (fails first); the height follows the font scale.
- [ ] 2.4 `NotificationsScreen` header: test that the title is one line at the largest scale and shares a line with the action at 1.0 (fails first); the `FlowRow`.

## 3. Sideways swipe (spec `mobile-home-tab-host`, design D5)

- [ ] 3.1 `AppShellScreenTest`: a sideways swipe on a Notifikasi row opens nothing, a tap still does (fails first); the feed pager still swipes.
- [ ] 3.2 `AppShellScreen`: the section area takes sideways drags.

## 4. iPhone permission (specs `mobile-fcm-token-registration`, `mobile-chat`, design D6)

- [ ] 4.1 `FcmPushSourceGuardTest`: the iOS provider contains no `requestAuthorization` (fails first). `iosTest`: with the permission undecided or denied, `currentToken()` is `null` and nothing is requested.
- [ ] 4.2 `IosFcmTokenProvider` reads `NotificationPermissionController.status()`; `PlatformModule` passes it.
- [ ] 4.3 `ChatThreadScreenTest`: allowing registers the token, refusing does not (fails first); `ChatThreadScreen`.
- [ ] 4.4 `AppShellScreenTest`: a resume asks again after `NoTokenAvailable`, and not after `Registered` (fails first); `AppShellScreen`.
- [ ] 4.5 `docs/03` § Notification Permission.

## 5. Texts

- [ ] 5.1 KDoc in `NotificationsApiClient`; the Purpose texts of `mobile-notifications-list` and `mobile-fcm-token-registration`.

## 6. Gates and verification

- [ ] 6.1 `ktlintCheck detekt :lint:detekt-rules:test`, `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest`.
- [ ] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [ ] 6.3 Android emulator on a local backend with synthetic users: the loading texts, the profile header, the member list and Notifikasi at normal and largest text size on 320 dp, a sideways swipe on a row, the permission prompt in a thread.
- [ ] 6.4 iPhone simulator: the same, and on a fresh install no prompt at sign-in, the prompt at the first chat message, no crash after allowing.
- [ ] 6.5 Before and after pictures (session-only, never committed); one general review pass; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
