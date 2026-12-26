## Why

Open Global in Beranda, scroll down, look at Notifikasi and come back: Beranda shows Sekitar from the top, and the place you were reading is gone. The same happens to the lists in Notifikasi, Pesan and Profil. The loaded data is still there; only the feed tab and the scroll position are thrown away on every section change.

Material 3 leaves the choice to the app but names this case: an app whose users switch between sections often should keep each section's state (scroll position, current tab).

## What Changes

- **A section returns as it was left.** Beranda keeps its feed tab and the scroll position of all three feeds, Notifikasi and Pesan keep their scroll position, Profil keeps its tab (Postingan or Disukai) and scroll position. It does not matter whether the user comes back by a tap or by Android back.
- **Feed tabs that are not on screen keep their position too.** Today only the open feed tab survives a pushed screen (a post, a thread); the other two restart at the top.
- **The text being read does not jump when something new arrives.** A user at the top of a list still sees the new item at the top. A user further down stays on the row they were reading, and the badge tells them that something is new (operator decision 2026-12-23).
- **The automatic reload of Notifikasi covers every loaded row.** Today it fetches page 1 only, which would throw a user out of a kept position further down, and a failed reload replaces the list with an error.
- **A tap on the open section scrolls it to the top** (operator decision 2026-12-23). Today such a tap does nothing. Until now, leaving a section and coming back was a quick way to the top; this change removes that way.

Sign-out, an expired session and another account start fresh. A pull to refresh, a new search and a changed radius behave as today.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-home-tab-host`: adds the kept section state and the tap on the open section; Android back returns to Beranda as it was left.
- `mobile-notifications-list`: the reload after a changed unread count covers the loaded rows, and a failure keeps them; "Tandai semua dibaca" leaves a notification that arrives right after the tap unread.
- `mobile-profile-post-tabs`: the selected tab survives a section change, so the refresh on return applies to the tab that is shown.
- `mobile-design-system`: a user who is already near the end of a post feed when a refresh ends gets the next page.

## Impact

- `:mobile:app` only, Android and iOS from the same shared code: `AppShellScreen`, `HomeScreen`, `NotificationsViewModel`; with the tap to the top also `PostFeedList`, `NotificationsScreen`, `ConversationListScreen` and one small helper in `ui/components`. The three feed screens draw their list in one branch, with or without the read-limit notice, so a reload that changes the notice keeps the place.
- Docs: `docs/03-UX-Design.md` (kept sections, tap on the open section); `docs/11-Engineering-Standards.md` § 2.3 (where section state is kept, what a reload after a shell signal must cover).
- No backend, wire, schema, string or dependency change. No admin surface. The guest home has one section and does not change.
