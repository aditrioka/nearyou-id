## Why

The Notifikasi list still renders as a flat, divider-separated list with a coral leading dot. Mockup frame 4 shows grouped rows, a per-type icon container, an unread tint and a time label (STG-4). The STG-7 staging smoke on 2026-12-11 also found two freshness bugs (STG-45):
- (a) After pull-to-refresh, a newly prepended row lands just above the viewport.
- (b) When the bottom-nav badge is lit and the user opens Notifikasi, the entry-scoped list still shows the stale (often empty, "Belum ada notifikasi") inbox until a manual pull-to-refresh.

Both live on the same screen, so they ship as one change.

## What Changes

- **Frame-4 groups.** The list renders its rows under group headers: **"Baru"** over the unread rows, then **"Sebelumnya"** over the read rows, each keeping the server's newest-first order. An empty group gets no header, and there is one inset divider between the groups and none between rows.
  - `docs/02`, `docs/03` and the shipped specs carry no grouping rule, so mockup frame 4 is the canonical source. The operator chose it literally on 2026-12-11 ("A · Persis frame 4").
  - Two side effects are deliberate and spec'd: an old unread row sits above newer read rows, and a row moves to "Sebelumnya" once it is marked read.
- **Per-type icon containers.** Each row leads with a 40dp circle holding a filled 20dp Material glyph, coloured by type family per frame 4:
  - like: coral;
  - reply: primary;
  - follow: secondary;
  - chat: tertiary;
  - auto-hide: warning;
  - premium: amber.
  The remaining system types join the nearest family, and unknown types get a neutral bell. Four new bundled filled glyphs: `visibility_off`, `mode_comment`, `chat_bubble`, `person_add`.
- **Row restyle (frame 4).**
  - An unread row gets a `surfaceContainerLow` tint plus a trailing **primary** dot (previously a leading coral dot).
  - The copy uses `bodyMedium`, in `onSurface` for read rows too.
  - A day/time label (`relativeDayTimeLabel`, the conversation-list idiom) sits under the copy and excerpt. Frame 4's relative ages ("5 mnt") are not adopted; see design D6.
  - The per-row dividers are removed.
- **STG-45a.** The notifications list stays pinned to the top when a refresh prepends rows. The #559 pin-to-top logic is lifted out of `PostFeedList` into one shared `PinToTopOnPrepend` helper that both lists call.
- **STG-45b.** `AppShellScreen` forwards its unread-badge count to `NotificationsScreen`. The entry-scoped `NotificationsViewModel` reloads page 1 when that count **changed** since its last report **and** exceeds the unread rows already loaded. A rise that lands mid-load queues one trailing reload. A plain section switch still never re-fetches.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `mobile-notifications-list`:
  - ADDED: frame-4 grouping, the row's icon container, tint and time label, and the unread-count reload.
  - MODIFIED: the VM-wiring requirement, whose "no re-fetch on section switch" wording now carves out the unread-count reload.
- `mobile-design-system`: RENAMED + MODIFIED "A feed list stays pinned to the top when posts are prepended" → "A list stays pinned to the top when items are prepended", so the rule covers the notifications list too, through one shared helper.

## Impact

- **Mobile only** (`:mobile:app` commonMain + tests; `:shared:resources` strings + 4 vector drawables). No backend, admin, wire, migration or new dependency.
- Files:
  - `screens/notifications/{NotificationsScreen,NotificationsUiState,NotificationsViewModel}.kt`;
  - `screens/shell/AppShellScreen.kt`;
  - `ui/components/{PinToTopOnPrepend (new),PostFeedList}.kt`;
  - `FakeNotificationsFlow` (a mutable outcome plus a load gate).
- Docs:
  - `docs/03-UX-Design.md` § In-App Notification List gains the grouping, icon and freshness lines.
  - `docs/11-Engineering-Standards.md` §2.3 registers the shell-owned "server has more" refresh trigger (design D5).
