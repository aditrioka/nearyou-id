## Context

- `SharedLabelSize` (`ui/components`) gives a row of equally wide items one font size at which every label fits on one line. The bottom bar and the feed tabs use it.
- `FollowToggle` fixes its height at 34 dp. The button text scales with the system setting, the height does not.
- The Notifikasi and Pesan rows are plain `clickable`s in a vertical list. A list only takes over vertical drags, so a sideways drag that ends inside the row still counts as a tap. Beranda has a pager that takes sideways drags.
- `IosFcmTokenProvider.currentToken()` calls `requestAuthorization`, and the shell asks for a token as soon as it opens. The in-thread prompt of `mobile-chat` checks for `NOT_DETERMINED`, so on iOS it never shows.
- The shell leaves the composition while another screen is on top, and its `LaunchedEffect(Unit)` runs again on return.

## Goals / Non-Goals

**Goals**
- Fix each defect at its cause with an existing component where there is one.
- The same picture as today at normal text size.

**Non-Goals**
- Push delivery on iPhone (apple-paid, #258), and any change to the prompt on Android.
- A review of every screen at the largest text size.

## Decisions

### D1: Reuse `loading`, and guard the posts text by file

The six screens switch to `Res.string.loading`. The search results keep `timeline_loading`, because they are posts and `mobile-search` names that key. One source-scan test lists the files that may use `timeline_loading`, so the next screen that copies a loading state fails there.

### D2: Profile counts share one size; the joined date wraps whole

- The three stat columns are equally wide, which is the case `rememberSharedLabelSize` is made for. Labels share one size and counts share one. An 8 dp end padding on the text keeps neighbours apart once they fill their columns; the columns do not move.
- The city row becomes a `FlowRow`. The pin and the city stay together, and "Gabung Des 2026" is one item, so it moves down whole.

### D3: The toggle height follows the font scale

`FollowToggle` uses 34 sp converted to dp, never below 34 dp. *Alternative*: `heightIn(min = 34.dp)`. With an open maximum, the button reports its 48 dp touch target as its layout height, and every row grows at normal text size.

### D4: The Notifikasi header is a `FlowRow`

Title and action sit at the two ends of one line, as now, and the action drops to a second line when the two do not fit. The title takes the shared-size call with itself as the only label, so it shrinks only when it alone is wider than the screen.

### D5: The section area takes the lift, not the drag

`Modifier.sidewaysSwipeIsNoTap()` sits on the shell's section area. When a finger moved sideways past the touch slop and no list, pager or slider used the movement, the lift is consumed before the row sees it, and the row drops its tap. It covers Notifikasi, Pesan and Profil at once. The guest feed had the same problem and the no-op `draggable` below; it uses the same modifier now.

*Alternatives*: a `draggable(Orientation.Horizontal)` that does nothing. This was the first version. It took the whole gesture as soon as it started more sideways than vertical, so a thumb moving in an arc no longer scrolled the list (found on the simulator). A filter in every row: each new row would need it. The same modifier at the app root: it would compete with the iPhone edge swipe that closes a pushed screen.

### D6: iOS reads the permission, the thread asks for it

- `IosFcmTokenProvider` takes the existing `NotificationPermissionController` and reads `status()`, which never prompts. Unless it is granted there is no token.
- The chat thread owns the prompt already. When the user allows it, the thread calls `FcmTokenRegistrar.registerCurrentToken()`. The push layer stays free of prompts and the chat ViewModel stays free of push.
- Permission can also appear in the system Settings while the app is in the background. The shell therefore asks for the token on `ON_RESUME`, but only while the last answer was `NoTokenAvailable`. A registered device sends no extra request.
- A user who already answered the prompt at sign-in keeps that answer; nothing asks twice.
- On iOS the thread goes straight to the system prompt, without the in-app rationale. Checked on the simulator (iOS app page in Settings, fresh install, nothing requested): there is no Notifications row until the app has asked. A user who pressed "Tutup" on the rationale would use up the one-shot and could never switch notifications on. Android keeps the rationale, because its system settings always offer the switch. The difference is one property on the existing seam, `NotificationPermissionController.asksWithoutRationale`.
- Both platforms claim the persisted one-shot. On iOS that is safe: the system prompt stays on the screen until it is answered, even when the app is closed under it (checked on the simulator).

*Alternative*: keep the prompt in the provider and call the provider later. Then any future caller of `currentToken()` prompts again.

## Standards conformance

- Uses the registered shared-size pattern, the existing permission seam (`NotificationPermissionController`, `NotificationPromptOneShot`) and the existing `FcmTokenRegistrar`. No new pattern, so docs/11 § Pattern Registry stays as it is.
- Lifecycle: `LifecycleEventEffect(ON_RESUME)`, as the shell's badge read does (docs/11 § 2).
- Common code uses no Compose API newer than 1.11.1, the version Android is held at (docs/11 § 1).

**Layers (docs/12)**: mobile only. No wire field, backend or admin surface is involved. Nothing new is deferred; iOS delivery keeps its existing deferred requirement (`mobile-fcm-token-registration` § "iOS FCM client config is deferred to the apple-paid lane").

## Risks / Trade-offs

- [Fewer iPhone users see the prompt, since some never chat] → intended by `docs/03`: a prompt with a reason converts better, and the prompt can only be shown once.
- [An iPhone with permission but no Firebase config must not crash] → checked on the simulator, where that is the normal state.
