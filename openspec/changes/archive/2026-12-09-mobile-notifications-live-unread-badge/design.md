## Context

`AppShellViewModel` (HomeRoute-entry scoped) fetches the unread count in `init` and again from the Notifikasi section's `DisposableEffect` `onDispose`. Android data-only FCM pushes are handled in `NearYouFirebaseMessagingService.onMessageReceived` → `IncomingPushHandler.handle`. The handler is built per message and deliberately needs no Koin: a data push can cold-start only the service, before `initKoin`. The backend dispatches pushes from the notification emit's post-commit hook (`fcm-push-dispatch`). iOS push needs APNs (apple-paid lane, #258), so no iOS push arrives today.

## Goals / Non-Goals

**Goals:** the badge reflects a notification that arrives while the shell is alive, and it is fresh after a return to the app or the shell. No new polling cost.

**Non-Goals:**
- Live refresh of the Notifikasi *list* while it is open: pull-to-refresh stays.
- Excluding rows with a masked actor from the count (#194 kept them counted).
- iOS push receipt (#258).
- Any backend change.

## Decisions

### D1 — Push-driven invalidation, not a foreground poll

The badge re-reads the count when a push arrives. The issue named two options, and polling loses on both counts:
- **Cost.** A poll keeps a Cloud Run instance awake for every open app, and staging cost is wake count.
- **Battery.** A poll drains the battery on a timer even when nothing changed.

The push already arrives for free, and the dispatcher sends it post-commit, so a count read triggered by it sees the new row.

The VM re-reads the server count; it never does `count + 1` locally. Server truth absorbs several cases without special handling:
- duplicate or batched chat pushes;
- a push for a row already read on another device;
- a mark-read racing the push.

### D2 — The signal is a Koin-single `StateFlow<Long>` counter

`NotificationArrivalSignal` holds `arrivals: StateFlow<Long>` and `onPushReceived()` (an atomic `update { it + 1 }`). Per docs/11 §2.3, an app-wide fact is a Koin-single `StateFlow` the VM observes; a `Channel` / `SharedFlow` bus is barred. The counter is that fact: the number of pushes this process has received.

The VM takes `StateFlow<Long>` as a constructor input, defaulting to a constant flow, the same shape as `AdFeedController`'s `purchaseConfirmed`. The shell resolves it fail-safe with `getOrNull`, the `rememberPremiumConfirmed` idiom: a screen test's own Koin module without the binding behaves as before.

The push handler resolves it with `KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<…>()`, the iOS `offerPushTapRouting` idiom. When Koin is not started (a push cold-starting only the service), there is also no shell VM to refresh. The next shell construction fetches in `init`, so a no-op is correct.

### D3 — Record every typed push, independent of display gating

`handle()` records the arrival after the render attempt, and does so whenever `type` is non-blank. That includes:
- notifications disabled (`areNotificationsEnabled() == false`);
- preview off;
- malformed `body_data`;
- a render that threw.

The server row exists in all of those cases. A blank `type` is not a notification push, so it records nothing.

The record runs in its own `try`, so a broken signal can never escape `onMessageReceived` (the existing never-throw contract).

### D4 — VM: `drop(1)` + an inline suspend read in `collect`

```kotlin
viewModelScope.launch { pushArrivals.drop(1).collect { unreadCount.value = flow.unreadCount() ?: 0L } }
```

- **`drop(1)`** skips the counter value current at construction, which the `init` fetch already covers.
- **Bursts.** The read runs inline in the collector, so while one read is in flight the `StateFlow` conflates further arrivals. A burst of N pushes costs at most two reads: the one in flight and one trailing.
- **Ordering.** This collector and the existing `refreshUnreadCount()` launches are independent. Two overlapping reads can complete out of order, which was already true of `init` against `onDispose`. Both read the same server truth within milliseconds of each other, so the effect is negligible.

### D5 — Silent `ON_RESUME` re-read on the shell, skipping the first resume

`AppShellScreen` adds `LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { shellViewModel.onResumed() }`. This is the docs/11 §2.3 pattern already used by Profile / PostDetail / Settings / FollowList.

The effect also fires on the first composition, and the `init` fetch already covers that moment, so `onResumed()` ignores its first call. A flag inside the VM tracks this. The flag survives rotation together with the VM.

Every later resume re-reads the count:
- a foreground return. This is the only live-ish path on iOS until #258. On Android it covers pushes dropped by the OS, and flavors without a Firebase config;
- the return from a root-stack overlay such as post detail, a chat thread or settings, where the user may have read things;
- a rotation, at the cost of one indexed `COUNT`. The canonical `ON_RESUME` pattern accepts the same cost on every screen that uses it.

### D6 — iOS push receipt is deferred, with a negative guard

The iOS hook would be `userNotificationCenter(_:willPresent:withCompletionHandler:)` on the existing `PushNotificationTapDelegate`. That cannot be exercised without APNs (#258), and it would also change foreground presentation. It is deferred as an explicit requirement (docs/12 §3, blocker category apple-paid).

A source scan asserts that no iOS source references `NotificationArrivalSignal`: the `iosMain` Kotlin, and the `iosApp` Swift host outside `Pods/` (Swift could reach the exported class through the framework). The #258 change MODIFIES that requirement when it wires the hook. A comment on #258 records the scope.

### D7 — The no-poll guard stays, renamed

`AppShellBadgeOneShotScanTest` becomes `AppShellBadgeNoPollScanTest`:
- it keeps the `while (` / `delay(` / `Timer` needles on the VM and the shell;
- it drops the `.collect` needle, since the VM now legitimately collects the push signal;
- it gains the iOS negative guard from D6.

The behaviour (push → re-read, burst conflation, resume skip-first) is pinned by `AppShellViewModelTest`, not by source scanning.

### D8 — A failed read leaves the count unchanged

Reads used to run only in the foreground, at construction and on a section leave. They now also run on every push (often in the background) and every resume, when the radio may still be waking. Mapping a failed read to 0 would clear a correct badge until the next trigger. So a failed or absent read changes nothing, the repo's silent re-read idiom (`ProfileViewModel`, `FollowListViewModel`). The count starts at 0, so a failed first read still shows no badge.

## Risks / Trade-offs

- **Extra reads.** Each push or resume costs one cheap indexed `COUNT`, and a burst costs at most two. There is no idle cost, unlike a poll.
- **Background reads.** The VM lives while the process does, so a push received in the background re-reads in the background. That is one request per push burst, and it makes the badge correct on return.
- **Missed pushes.** A push Android drops in Doze, or a type sent with no push, is not live. It is picked up on the next resume or section leave, which is the bounded staleness the issue accepted for v1.
