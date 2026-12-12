## Context

`NotificationsScreen` currently renders a flat `LazyColumn`:
- one row per notification, with a coral leading dot when unread;
- a `HorizontalDivider` between rows;
- no time label.

Mockup frame 4 (`dev/mockups/nearyou-screens-mockup.html`, "Notifikasi") shows these elements:
- two `.subhead` group labels, "Baru" (primary) over the unread rows and "Sebelumnya" (muted) over the read rows, with one inset divider between the groups;
- a 40dp circular icon container per row, tinted by notification type;
- a `surfaceContainerLow` tint on unread rows, plus a trailing 8dp primary dot;
- a `labelSmall` time line under the copy and excerpt.

The STG-7 staging smoke (2026-12-11) found two freshness bugs on the same screen:

- **STG-45a.** A pull-to-refresh that prepends a new row leaves it just above the viewport. `LazyColumn` keeps the previous first item's key anchored, so the viewer sees only the old first row. `PostFeedList` fixed the same thing in #559 with `requestScrollToItem(0)` in a `SideEffect`, but that fix lives inline in `PostFeedList`.
- **STG-45b.** `NotificationsViewModel` is scoped to the HomeRoute entry. It loads once and, by spec, never re-fetches on a section switch. The shell's unread badge is re-read on resume and on push arrival (`mobile-notifications-live-unread-badge`). So the badge can light while the loaded list is stale. Opening Notifikasi then shows the old list, often the empty state "Belum ada notifikasi", until a manual pull-to-refresh.

Constraints:
- No wire change: every row type is already on `GET /api/v1/notifications`.
- Strings come only from CMP Resources.
- Icons are Material glyphs bundled in `:shared:resources`.
- docs/11 §2.2 state rules apply.

## Goals / Non-Goals

**Goals:**
- Render frame 4's grouping, icon containers, unread treatment and time label with theme tokens.
- Project the grouping in the Compose-free `NotificationsUiState`, so it is unit-testable.
- Pin a viewer who is at the top of the list when rows are prepended, using the same code as `PostFeedList`.
- Reload a stale list on entry when the unread count says the server holds unread rows the list lacks. A plain section switch still costs no fetch.

**Non-Goals:**
- Backend, wire or admin changes. Admin has no notifications-list surface.
- Rendering quote marks around excerpts. The frame shows them, but they are decorative and out of scope.
- Rendering a premium-tier notification type. No such type is emitted today. `subscription_*` rows use the premium family.
- Polling. The list follows the badge's own triggers (re-read on resume, on leaving Notifikasi and on push arrival); nothing is polled.
- Day-bucket headers ("Hari ini" / "Kemarin"). The operator chose the frame-4 read-state groups (D1).

## Decisions

### D1 — Group by read state, frame-4 literal (operator decision, 2026-12-11)
Rows are partitioned into **Baru** (unread, `read_at == null`) and **Sebelumnya** (read). Each group keeps the server's newest-first order. An empty group renders no header, and one inset divider separates two non-empty groups.
- **Why:** this is exactly what frame 4 draws, and it answers the user's real question ("what haven't I seen?").
- **Alternatives considered:**
  - (B) day headers ("Hari ini" / "Kemarin" / date). These would need a clock in the projection and would show the read state twice.
  - (C) a hybrid: read-state groups with day sub-headers. This adds density the frame does not show.
- **Decision:** no doc or spec defines a grouping, so frame 4 is canonical. The operator chose (A) on 2026-12-11, verbatim "A · Persis frame 4 (Recommended)".
- **Deliberate side effects:** an old unread row sits above newer read rows, and a marked-read row moves to Sebelumnya. Both are spec scenarios, so a later reader does not "fix" them as bugs.

### D2 — Grouping and icon kind live in the pure projection
`NotificationsUiState.Content` keeps `rows` and derives `groups = groupNotificationRows(rows)`. `NotificationRow` gains:
- `createdAt`, the wire ISO string;
- `iconKind`, an enum mapped from `type` by `notificationIconKind`.

Colours and drawables stay in the composable, because theme tokens are Compose-only. This keeps commonTest coverage deterministic and follows the existing `notificationsUiState` projection, so no second state pattern is added.

Type → icon family follows frame 4. Types the frame leaves out join the closest family:
- `chat_message_redacted` joins chat;
- `account_action_applied` and `privacy_flip_warning` join warning, with their own glyphs;
- `subscription_*` joins premium;
- everything else, including unknown future types, gets a neutral bell.

### D3 — Rows move between groups on mark-read, animated
Marking a row read moves it from Baru to Sebelumnya. The header item and each row use `Modifier.animateItem()`, so the move reads as motion, not a jump.
- **Alternative:** freeze the groups for the session (rows keep their group until the next load). That needs a second "group snapshot" state beside the outcome, for little gain. The deep-link tap navigates away immediately anyway.

### D4 — One shared `PinToTopOnPrepend` helper (STG-45a)
The #559 logic (remember the first key; in a `SideEffect`, if it changed and the list is at index 0 / offset 0, call `requestScrollToItem(0)`) moves out of `PostFeedList` into `ui/components/PinToTopOnPrepend.kt`. `PostFeedList` and `NotificationList` both call it. The notifications key is the first row's id; the header's key never changes. Extracting the helper keeps one pattern for one concern, so the `mobile-design-system` requirement generalises to "every list that can prepend uses it" instead of gaining a second copy.

### D5 — The shell forwards the unread count; the VM decides (STG-45b)
`AppShellScreen` passes `shellState.unreadCount` into `NotificationsScreen(unreadCount = …)`. The screen bridges it with `LaunchedEffect(viewModel, unreadCount) { viewModel.onUnreadCount(unreadCount) }`. This uses the same mechanics as the feed VMs' `onFeedReloadKey`, an established parameter → VM bridge (`NearbyTimelineScreen`, docs/11 §2.3).

`onUnreadCount(count)` follows these rules:
- **The first report is only recorded.** The init load is already current. This is the `onFeedReloadKey` idiom.
- **Reload only when the count changed since the last report AND exceeds the unread rows already loaded.**
  - "Changed" keeps a plain section switch free of fetches. The badge is re-read on leave, so an unchanged count means nothing new.
  - "Exceeds loaded unread rows" is the baseline rather than "rose since last time", because the shell count goes stale-high while the section is open: reading rows here does not lower it until the leave re-read. Example: 3 unread → mark all read here → a push → the re-read says 1. "Rose" would miss this; "1 > 0 loaded unread" catches it.
- **A qualifying report during an in-flight load sets `reloadQueued`.** When the load settles, its `finally` runs one trailing reload, but only if the count still exceeds the settled rows. The in-flight fetch may predate the push, and stacking a concurrent fetch would race the cursor.

Alternatives considered:
- *Reload on every entry.* Simple, but it contradicts the "no re-fetch on section switch" contract and costs a fetch per tab tap.
- *Pass the shell VM's `uiState` into the VM constructor* (the docs/11 §2.2 sibling-StateFlow input). This is mechanically possible, because `AppShellViewModel` lives in the same HomeRoute store. It was rejected because that pattern combines a sibling's read into the consumer's derived state, while this signal is an imperative reload trigger. Collected in `viewModelScope`, it would reload in the background on every badge change while another section is showing, since the VM outlives the section's composition. That spends fetches on a list nobody is looking at. The parameter bridge runs only while the section is composed. Re-entry after a background change still reloads, because the first report on re-entry carries the changed count.

This is a new trigger kind for "refresh a screen" (a shell-owned server-has-more signal), so docs/11 §2.3's list of refresh triggers gains a bullet naming it, in the same PR.

### D6 — Time label reuses `relativeDayTimeLabel` (a declared mockup deviation)
The row's time line is `relativeDayTimeLabel(createdAt, clock.now())`, the conversation-list idiom:
- today → the clock time ("09.12");
- yesterday → "Kemarin";
- the rest of the past week → the short weekday;
- older → the date.

`NotificationsScreen` and `NotificationsContent` take an injectable `clock: Clock = Clock.System`, so tests pin "Kemarin" deterministically.

Frame 4 draws relative ages instead ("5 mnt", "1 j", "2 hr"). That format is not implemented anywhere in the app: post cards render a date where their frames show "5 mnt" too. A relative age also goes stale on screen unless a ticking clock recomposes the list. The frame's "Kemarin" rows match the helper exactly. Adopting relative ages app-wide (post cards, conversations, notifications) would be its own change with a shared helper and strings, not a third time-label idiom added here. The operator accepted this deviation on 2026-12-11, verbatim "Pakai yang ada, STG baru (Recommended)". App-wide relative ages are tracked as STG-46, a separate change; this PR builds no relative-age helper.

### Standards conformance (docs/11)
- **State holder (§2.2):** unchanged. The entry-scoped `NotificationsViewModel` still has its single `uiState` via `stateIn(WhileSubscribed(5_000))` over the pure `notificationsUiState` projection. Grouping is computed in the Compose-free UiState. `isRefreshing` and the footer and deep-link signals stay separate flows.
- **Refresh trigger (§2.3):** the parameter → VM bridge copies `onFeedReloadKey`. The new trigger kind gets its bullet in §2.3 (tasks).
- **Compose performance (§2.4):** stable keys (`row.id`, `"group:<kind>"`) and `animateItem`. The `contentType` debt is unchanged.
- **UI substrate (`mobile-design-system`):** the prepend pin is one shared helper. Glyphs come from `Res.drawable` and colours from `MaterialTheme.colorScheme` plus the `NearYouColorScheme` extensions (`locationPin*`, `premiumBadge*`, `warning*`), with no literals.
- **Testing (§2.7):** projection and VM in commonTest; screen behaviour in the Robolectric `NotificationsScreenTest` (already on the Release-variant exclude list); the shell wiring in `AppShellScreenTest`.

### Cross-layer scope (docs/12)
**Mobile only.** The capability is the presentation and freshness of an existing read API.
- Backend: no change. The wire already carries `type`, `read_at`, `created_at` and `body_data` for every row.
- Admin: no notifications-list surface exists or is planned.

So no layer is deferred and no docs/12 §3 requirement is needed.

## Risks / Trade-offs

- **[Risk] Rows jumping between groups on mark-read could disorient.** → `animateItem()` on the rows and headers. Tapping a row deep-links away, so the move mostly happens off-screen.
- **[Risk] The badge count is a server count while the list holds only page 1.** With many unread rows, the count can exceed the loaded unread rows forever. → The "changed" gate stops repeat fetches: an unchanged count never reloads.
- **[Trade-off] A push while the section is open reloads page 1.** The shell re-reads the count on push arrival (Android), and the bridge forwards it. The reload resets paging exactly like a pull-to-refresh. A viewer at the top sees the new row pinned (D4). A viewer scrolled past page 1 loses the appended pages, and the list re-anchors at their index. This is accepted: it is the pull-to-refresh behaviour, and the reload when the count rises is the STG-45b ask.
- **[Trade-off] A net-zero count change does not reload.** Example: one row read on another device while one new notification lands. The count is unchanged, so the "changed" gate keeps the list. Accepted: the next push, resume or pull-to-refresh corrects it, and the alternative is a fetch on every section switch.
- **[Risk] A count-driven reload can overtake an in-flight mark-read PATCH,** so the row comes back unread. Pull-to-refresh already had this race; a push now triggers it automatically. Accepted: the PATCH still lands server-side, and the next reload shows the row read.
- **[Risk] Robolectric cannot prove scroll pinning visually.** → The STG-45a test asserts the prepended row's unclipped `positionInRoot` is inside the list bounds. A mutation check (drop the helper call → test fails) is a task. Device E2E covers the real gesture.

## Migration Plan

Client-only. It ships with the next app build. No flag, data migration or rollback step: reverting the commit restores the flat list.

## Open Questions

- None. The operator settled both on 2026-12-11:
  - the grouping shape is (A), frame-4 literal (D1);
  - the time label keeps `relativeDayTimeLabel`, with app-wide relative ages tracked as STG-46 (D6).
