## 1. Pre-flight

- [x] 1.1 Confirm no substrate change: no `gradle/libs.versions.toml` edit, no Flyway migration, no new module (Dockerfile COPY list and README module list unaffected). `LifecycleEventEffect` is already on the `:mobile:app` classpath.

## 2. Mobile: arrival signal + live badge (`mobile-push-message-handling`, `mobile-home-tab-host`, design D2–D5)

- [x] 2.1 `notifications/NotificationArrivalSignal.kt` (commonMain): `arrivals: StateFlow<Long>` + `onPushReceived()` (`update { it + 1 }`), with KDoc citing docs/11 §2.3.
- [x] 2.2 `di/MobileModule.kt`: `single { NotificationArrivalSignal() }` beside `PushTapNavSignal`.
- [x] 2.3 `AppShellViewModel`: add the `pushArrivals: StateFlow<Long>` constructor input (default constant flow). In `init`, collect `pushArrivals.drop(1)` with an inline suspend read. Add `onResumed()`, which skips its first call and then calls `refreshUnreadCount()`. Rewrite the KDoc that says the badge is one-shot.
- [x] 2.4 `AppShellScreen`: resolve the signal fail-safe (`getKoin().getOrNull`) and pass `arrivals` to `viewModel { AppShellViewModel(flow, arrivals) }`. Add `LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { shellViewModel.onResumed() }`. Update the badge KDoc and comments.
- [x] 2.5 `IncomingPushHandler` (androidMain): add a constructor input `onArrival: () -> Unit` that defaults to the fail-safe Koin resolution (`KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<NotificationArrivalSignal>()?.onPushReceived()`). In `handle`, after the render try, record the arrival when `type` is non-blank, inside its own try.

## 3. Mobile tests

- [x] 3.1 `NotificationArrivalSignalTest` (commonTest): it counts arrivals as state.
- [x] 3.2 `AppShellViewModelTest`:
  - an arrival re-reads the count and projects it;
  - the value current at construction is not re-read;
  - a burst during an in-flight read (suspending fake) costs at most one trailing read;
  - `onResumed` skips the first call and re-reads on the next;
  - a failed first read shows no badge, and a failed re-read keeps the current count (design D8);
  - the existing construction / leave-refresh / zero tests stay green.
- [x] 3.3 `IncomingPushHandlerTest` (Robolectric):
  - a typed push records once;
  - notifications disabled records once;
  - malformed `body_data` records once;
  - a blank or missing `type` records nothing;
  - a render that throws still records the arrival;
  - a throwing callback does not escape and the notification still posts;
  - the default record is a no-op without Koin (guarded against a leaked Koin) and increments the bound signal.
- [x] 3.4 `AppShellScreenTest`: a lifecycle `STARTED` → `RESUMED` round trip re-reads the count once.
- [x] 3.5 Rename `AppShellBadgeOneShotScanTest` to `AppShellBadgeNoPollScanTest`. Keep the no-poll needles on the VM and the shell, drop the `.collect` needle, and add the iOS negative guard (no `iosMain` Kotlin or `iosApp` Swift source outside `Pods/` references `NotificationArrivalSignal`).
- [x] 3.6 Koin resolution: the production module resolves `NotificationArrivalSignal` as a single (same instance twice).

## 4. Docs

- [x] 4.1 `docs/03-UX-Design.md` § In-App Notification List: say that the tab-bar badge refreshes on open, on leaving Notifikasi, on a push arrival (Android) and on returning to the app, and is never polled.
- [x] 4.2 Comment on [#258](https://github.com/aditrioka/nearyou-id/issues/258): its scope now includes recording `NotificationArrivalSignal` from the iOS foreground-presentation hook, and MODIFYing the deferred requirement.

## 5. Verification (pre-archive gates)

- [x] 5.1 Gate (docs/13 §5): `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, plus `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`.
- [x] 5.2 Review: one general lens (no migration, no security-invariant path). Apply the findings and record `Review findings applied: …` in the PR body.
- [x] 5.3 Local Android E2E on an emulator against a local backend:
  - **Resume path.** With the app on Home, a second user likes a post; then the app goes to the background and returns. SEBELUM (main APK): the badge stays stale. SESUDAH (branch APK): the badge appears.
  - **Push path.** A real FCM data push reaches the handler while the app sits on Home, and the badge updates without leaving the screen.
  - Evidence goes in the session notes folder and is never committed. A text verification log goes in the PR body. iOS is covered by the CI `ios-test` lane (operator, 2026-12-06).
- [x] 5.4 At archive: rewrite the Purpose line of `openspec/specs/mobile-notifications-list/spec.md` ("live unread-badge updates ([#197]) remain explicitly deferred"), since the delta sync does not touch Purpose text.
