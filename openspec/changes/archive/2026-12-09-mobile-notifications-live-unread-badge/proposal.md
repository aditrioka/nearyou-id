## Why

The Notifikasi unread badge is fetched once: when the shell is composed, and again when the user leaves the Notifikasi section ([#197](https://github.com/aditrioka/nearyou-id/issues/197)). A notification that arrives while the user sits on Home does not bump the badge until one of those triggers happens. The spec also promises a re-read "on shell resume", but nothing implements it: returning to the app from the background, or from a post / chat / settings overlay, leaves the badge stale. The staging feature-complete push (STG-7) wants a badge that reflects reality.

## What Changes

- **Push-driven refresh (Android).**
  - The Android push handler (`IncomingPushHandler`) records every received notification push on a new app-wide signal, `NotificationArrivalSignal`. This is a Koin-single `StateFlow<Long>` arrival counter (docs/11 §2.3, "an app-wide fact").
  - The record is independent of display: it happens even when `POST_NOTIFICATIONS` is denied, the preview preference is off, `body_data` is malformed or the render fails. The notification row exists on the server regardless.
  - The shell's `AppShellViewModel` observes the signal and re-reads `GET /api/v1/notifications/unread-count` on each arrival.
  - A burst of pushes collapses to at most one read in flight plus one trailing read, because the `StateFlow` conflates.
  - The app re-reads the server count; it never increments a local count, so the server stays the source of truth.
- **Resume re-read (both platforms).** The shell forwards `ON_RESUME` to the VM, the canonical docs/11 §2.3 "silent `ON_RESUME` re-read". The VM skips the first resume, because the construction fetch already covers it. Every later resume re-reads the count: a foreground return, the return from a root-stack overlay, a rotation.
- **A failed re-read keeps the badge.** Reads now also run on background pushes and resumes, when the network may be waking. A failed or absent read leaves the current count unchanged instead of mapping it to 0, so a flaky read never clears a correct badge.
- **Still no polling.** No timer, loop or repeating delay. The source-scan guard keeps asserting that, and drops only its "no `.collect`" needle, since the VM now legitimately collects the signal.
- **iOS push-driven refresh deferred.** iOS push is not live (apple-paid lane, [#258](https://github.com/aditrioka/nearyou-id/issues/258)), so nothing on iOS records arrivals yet. iOS gets the resume re-read now. A negative guard keeps iOS code (`iosMain` and the Swift host) from recording arrivals until #258 wires a foreground-presentation hook.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-home-tab-host`: the Notifikasi badge requirement changes from one-shot to live. The count is still fetched on composition and on leaving the section. It is also re-read on each push arrival and on each non-first `ON_RESUME`, and it is never polled. The "Badge is one-shot" scenario is replaced.
- `mobile-push-message-handling`: one requirement is ADDED for the Android receipt signal: every typed push is recorded, it never throws, and a missing Koin context makes it a no-op. One requirement is ADDED for the iOS deferral, with its negative guard.
- `mobile-notifications-list`: the load-more requirement's aside ("the unread-badge count remains the shell's separate one-shot concern") drops "one-shot". Its behaviour is unchanged. At archive, the capability Purpose drops #197 from its deferred list.

## Impact

- **Code (mobile only).**
  - `notifications/NotificationArrivalSignal.kt` (new)
  - `di/MobileModule.kt` (the single)
  - `screens/shell/AppShellViewModel.kt`
  - `screens/shell/AppShellScreen.kt` (pass the signal, add `LifecycleEventEffect(ON_RESUME)`)
  - `androidMain/.../push/IncomingPushHandler.kt` (record the arrival)
- **Tests.** `AppShellViewModelTest`, `IncomingPushHandlerTest`, `AppShellScreenTest` (resume re-read), the source-scan guard (renamed `AppShellBadgeNoPollScanTest`, plus the iOS negative guard), and a Koin resolution check.
- **Docs.** `docs/03-UX-Design.md` § In-App Notification List gets one clause on when the tab-bar badge refreshes.
- **Unchanged.**
  - Backend: `unread-count` and the FCM dispatch already exist; the dispatcher runs post-commit, so the count read after a push sees the row.
  - Admin: no surface.
  - No migration, no new module, no dependency (`lifecycle-runtime-compose`'s `LifecycleEventEffect` is already used by Profile / PostDetail / Settings).
  - The unread count still includes rows whose actor the list masks. That is consistent with #194; excluding them would be a separate decision.
