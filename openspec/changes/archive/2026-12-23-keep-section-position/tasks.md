Tests come first in groups 1 to 4 and must fail on the old code.

## 1. Sections and feeds keep their state (spec `mobile-home-tab-host` § A section returns as it was left, design D1 to D4, D7, D8)

- [x] 1.1 `AppShellScreenTest`: Beranda keeps Global and its position without a new request; every feed keeps its own position; Notifikasi, Pesan and Profil keep theirs.
- [x] 1.2 `AppShellScreenTest`: a new conversation row on return, once from the top and once from further down; hidden sections are not composed, issue no request and mark nothing as read, and each count is re-read once.
- [x] 1.3 `AppShellScreenTest` under the real `appEntryProvider` (`TestNavHost`): the feeds that were not open keep their position after a pushed screen; a sign-out and a sign-in start on Nearby at the top.
- [x] 1.4 `AppShellScreenTest` with a saved-state round trip: hidden sections come back.
- [x] 1.5 `HomeTabHostScreenTest`: leaving in the middle of a swipe comes back on the tab that was last at rest, without an offset.
- [x] 1.6 `AppShellScreen`: one `SaveableStateHolder` keyed by the name of the `Section`. `HomeScreen`: one keyed by the name of the `Tab` outside the pager, and a pager state created from `selectedTab`.
- [x] 1.7 `AppShellFlowIosTest`: Global and its position survive Profil and back.
- [x] 1.8 `AppShellScreenTest`: the saved keys are names, so they are the same in a new process.
- [x] 1.9 `AppShellScreenTest`: an own post while the other feed is scrolled down, once within its first page and once past it.
- [x] 1.10 `AppShellScreenTest`: an own post whose reload brings the read-limit notice keeps the place, and shows the notice to a user at the top. The three feed screens draw their list in one branch.
- [x] 1.11 `AppShellScreenTest`: an own post whose reload takes the notice away keeps the place; one made while the other feed is at its very end still loads the next page. `PostFeedListTest`: the notice comes and goes over unchanged posts; the next page is asked for again when a refresh is over.

## 2. Android back and Profil (spec `mobile-home-tab-host` § Android back from a section returns to Beranda; spec `mobile-profile-post-tabs`)

- [x] 2.1 `AppShellScreenTest`: back returns to Global at its position. The existing back tests stay green.
- [x] 2.2 `AppShellScreenTest`: Disukai is still selected after a section change, without a loading state.
- [x] 2.3 `ProfileScreenTest`: replace `disukai_shownAfterTheSectionReEnters_…`, which expects the reset, with the new scenario, inside a `SaveableStateHolder` as in the shell: the shown tab refreshes once on return, the other one once when it is next shown.

## 3. Notifikasi reload covers the loaded rows (spec `mobile-notifications-list`, design D5)

- [x] 3.1 `NotificationsViewModelTest`: two loaded pages and one new row read three pages and replace the list once, without the pull indicator; vanished rows do not make it read on; a short list costs one request; a failure on page 1 and on page 2 keeps the rows, and the same count reported again reloads; an empty list shows the error; a page requested during the reload loads, one in flight or failed when it lands is requested again; a row read meanwhile stays read. The existing count tests stay green.
- [x] 3.2 `AppShellScreenTest`: a user in the second page of Notifikasi stays on their row when the badge count rises while they are away.
- [x] 3.3 `NotificationsViewModel`: the count-triggered reload.
- [x] 3.4 `NotificationsViewModelTest`: "Tandai semua dibaca" during a reload or a further page covers their rows, and a row that arrives after it stays unread. The rows that were on screen are flipped; a silent reload asks the server about the others.

## 4. Tap on the open section (spec `mobile-home-tab-host` § A tap on the open section scrolls it to the top, design D6)

- [x] 4.1 `AppShellScreenTest`: each section scrolls to its top without a request; Beranda scrolls only the open feed; a tap that opens a section does not scroll it; the empty state ignores the tap.
- [x] 4.2 The tap count in `AppShellScreen`, the helper in `ui/components`, and its calls in `PostFeedList`, `NotificationList` and `ConversationRows`.
- [x] 4.3 `docs/03` and `docs/11` § 2.3: the rule and the `CompositionLocal` exception.

## 5. Docs

- [x] 5.1 `docs/03-UX-Design.md`: sections and feed tabs return as they were left, what starts fresh, and the line on Android back.
- [x] 5.2 `docs/11-Engineering-Standards.md` § 2.3: where section and feed tab state is kept; a reload after a shell signal covers the loaded rows and keeps them on a failure.
- [x] 5.3 KDoc that describes the old reset or the page 1 reload: `AppShellScreen`, `HomeScreen`, `ProfilePostsSection`, `ProfileViewModel`, `NotificationsScreen`, `NotificationsViewModel`. At archive, the same sentence in the Purpose of `mobile-notifications-list`.

## 6. Gates and verification

- [x] 6.1 No Compose API newer than 1.11.1 in common code (Android stays on it; iOS builds with 1.12.2). `ktlintCheck detekt :lint:detekt-rules:test`, `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest`.
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 6.3 Android emulator on a local backend with synthetic users, old build against new build: every section by tap and by back; all three feeds, also after a pushed post; a like and a message that arrive while away, once from the top and once from further down; a section change in the middle of a swipe; sign-out and sign-in; the tap on the open section; the app ended in the background; an own post while scrolled down, within the first 30 posts and past them.
- [x] 6.4 iPhone simulator, same backend: the same section changes; the edge swipe still does nothing on a section; the tap on the open section, by touch and by an accessibility press on the bar item (the action VoiceOver sends); an own post while scrolled down.
- [x] 6.5 Before and after pictures or a short recording (never committed); one general review pass; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
