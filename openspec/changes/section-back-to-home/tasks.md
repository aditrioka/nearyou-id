## 1. Section back (spec `mobile-home-tab-host` § Android back from a section returns to Beranda, design D1, D2)

- [x] 1.1 `AppShellScreen`: `isTopEntry` parameter (default true) and one `NavigationBackHandler`, enabled for a non-Home section on the top entry on Android; `appEntryProvider` passes whether `HomeRoute` is the last entry.
- [x] 1.2 `AppShellScreenTest`: back on Notifikasi, Pesan and Profil selects Beranda and a second back leaves the app; back on Beranda with Global open leaves the app; each back re-reads only its own count, Profil none.
- [x] 1.3 `AppShellScreenTest` under the real `appEntryProvider` (`TestNavHost`): back during and after the opening animation closes the pushed screen and keeps Profil; back during the closing animation selects Beranda.
- [x] 1.4 `GuestHomeScreenTest`: back leaves the app. `AppShellFlowIosTest`: a back event on Profil is not consumed.
- [x] 1.5 `docs/03`: section back and the feed tab label rule. `docs/11` § 2.3: the top-entry gate for a back handler under pushed screens.

## 2. Feed tab labels (spec `mobile-home-tab-host` § Feed tab labels stay whole on one line at every text size, design D3)

- [x] 2.1 Move `SharedLabelSize` to `ui/components/` with `rememberSharedLabelSize`; the bottom bar uses it unchanged.
- [x] 2.2 `HomeFeedTabRow` labels: one line, shared size.
- [x] 2.3 `HomeTabHostScreenTest` with native text metrics: whole and equal at font scale 2.0, `titleSmall` at 1.0, scaled down at 0.85.
- [x] 2.4 Check `FollowListScreen` and `ProfilePostsSection` on a device at the largest text size on a narrow screen; same call where a label breaks.

## 3. Reply avatar (spec `mobile-post-detail`, design D4)

- [x] 3.1 `PostDetailScreenTest`: one click action in the reply identity, a touch on the avatar still opens the profile (fails first); swap the modifiers in `PostDetailReplies`.

## 4. Thread partner after an offline open (spec `mobile-chat`, design D5)

- [x] 4.1 `ChatThreadHeaderMenuTest`: offline open then automatic reload (fails first); a read in flight awaited, then once more only after a failure; a loaded partner not read again; a masked partner from the second read; the existing refresh test with a failed first page.
- [x] 4.2 `ChatThreadViewModel`: the re-read after a `Loaded` first page.

## 5. Unread number spoken once (spec `mobile-chat`, design D6)

- [x] 5.1 `ConversationListScreenTest` on the merged row: the description and no "3" text part, for a partner without Premium (fails first); `UnreadBadge` uses `clearAndSetSemantics`.

## 6. Gates and verification

- [x] 6.1 `ktlintCheck detekt :lint:detekt-rules:test`, `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest`.
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 6.3 Android on a local backend with synthetic users: back from each section by button and gesture, with a sheet, a dialog, the keyboard and a pushed screen open; the guest home; the tab rows at normal and largest text size in light and dark; TalkBack on a reply and a conversation row; a thread opened offline, then online.
- [x] 6.4 iPhone simulator: the edge swipe on a section changes nothing; the tab rows at normal and largest text size; the accessibility tree of a reply and a conversation row; a thread opened offline, then online.
- [x] 6.5 Evidence panels (session-only, never committed); one general review pass; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
