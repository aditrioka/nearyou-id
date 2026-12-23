## Context

- `AppShellScreen` renders the selected `Section` with a plain `when`. The section that is left drops out of the composition, and with it every `rememberSaveable` value inside: Home's feed tab, Profil's tab, and the `LazyListState` of every list. The ViewModels belong to the `HomeRoute` entry and stay, so the data is still loaded.
- A screen pushed over the shell is different: Navigation 3's saveable decorator saves the whole `HomeRoute` entry, so the open section comes back at its position. This was checked in the library source and does not change. It has one gap, see D2.
- Notifikasi reloads by itself when its badge count changes; Pesan and Profil re-read silently on every return; the feeds do not re-read on return.
- Material 3 (navigation bar guidelines, read 2026-12-23) allows both keeping and resetting a section, recommends keeping for apps with frequent switching, and says that tapping the active item should scroll to the top.
- The Compose sources named here were read at v1.11.1 and v1.12.2. The parts used are the same in both. That matters because the Compose upgrade that lands first raises only iOS to 1.12.2; Android stays on 1.11.1, so common code uses no API that is new in 1.12.

## Goals / Non-Goals

**Goals**
- Every section comes back with the tab and the scroll position it had, on Android and iOS.
- The row being read does not move when something new arrives.
- Hidden sections do as little as today.

**Non-Goals**
- A "new posts" button or any other new hint. The badges on Notifikasi and Pesan already show that something is new; the feeds do not re-read on return.
- Refreshing a feed by tapping Beranda. Pull to refresh does that.
- Scrolling to the top by tapping an open feed tab (Sekitar, Mengikuti, Global).
- Keeping a position across a cold start on iOS, or anything new for Android process death.

## Decisions

### D1: A `SaveableStateHolder` around the section content

```kotlin
val sectionStates = rememberSaveableStateHolder()
sectionStates.SaveableStateProvider(selectedSection.name) { when (selectedSection) { … } }
```

This is the Compose tool for exactly this case, and it is what Navigation 3 uses for its entries. The hidden section still leaves the composition, so its effects end as before: the count re-read on leaving Notifikasi and Pesan, and the resume re-read on return, need no change. What is kept is a handful of numbers per section: the tab, the pager page, and an index and an offset per list.

The key is the name of the section, and of the feed tab in D2, not the enum value. Compose mixes the hash of this key into the keys of everything saved inside, and the hash of an enum differs per process. With the enum itself as the key, the device check showed that Android restored neither the feed tab nor a position after it had ended the process, which worked before this change for the open section. A test reads the saved keys and fails on one that is not a string.

*Alternatives*: keeping all four sections composed would keep their effects running, so hidden sections would load and re-read. Hoisting every `LazyListState` to the shell needs parameters through every screen, and the state would survive an error screen and then land somewhere in a fresh list.

### D2: A second holder around each feed, outside the pager

`HorizontalPager` has its own saved state per page, but when the pager itself is saved it drops the state of pages that are not on screen at that moment. With D1 alone, only the open feed tab would keep its position. This gap already exists today: open Global, open a post and close it, and Sekitar is back at the top.

`HomeScreen` therefore creates its own holder outside the pager and wraps each page's feed in `SaveableStateProvider(tab.name)`. That fixes section changes and pushed screens at once, without touching the Navigation 3 setup.

### D3: The pager comes back on a whole tab

`rememberPagerState` also saves how far the pager was between two pages. If the user leaves in the middle of a swipe, or taps a feed tab and then another section within the same animation, Beranda would come back stuck between two feeds. `HomeScreen` already keeps the last tab at rest in its own saved `selectedTab`, so the pager state is created from that with a plain `remember` and saves nothing itself.

### D4: What a user sees when something new has arrived

| Where the user was | What happens on return |
|---|---|
| At the very top | The new row is shown at the top. `PinToTopOnPrepend` works as today, also after the user's own new post. |
| Further down | The row they were reading stays. The new rows are above it; the badge (dot on Notifikasi, number on Pesan) stays lit until they are read. |

Both follow from existing code. A list is first drawn with the retained rows, so a re-read that lands while the section is open is anchored on the first visible row's key. The user reaches the new rows by scrolling up, or by tapping the open section (D6).

**Decided by the operator (2026-12-23).** *Alternative, not chosen*: opening Notifikasi and Pesan at the top whenever something new arrived. It shows the news sooner, but the user loses the place they were reading, and the four sections would follow two rules.

### D5: The automatic reload of Notifikasi covers the loaded rows

`NotificationsViewModel.onUnreadCount` calls the same `reload()` as a pull: page 1 only. That was harmless while every return started at the top. With a kept position at row 33, the list would shrink to 20 rows and throw the user to its end; a failed reload would replace the list with an error.

docs/11 § 2.3 already names the answer for a list whose old rows would be wrong: a silent re-read that follows the cursor until it covers every loaded row, then replaces the list once. `ConversationListViewModel` does this, and Notifikasi takes over its rules for the indicator, for load-more during the read, and for a failure. Three points differ:

- **When to stop.** Pesan stops at the number of rows it had. New notifications push the old ones down, so that rule would drop the oldest rows, which are the ones a user at the end of the list is reading. Counting the new rows on top does not work either, because loaded rows can disappear on the server. The list is sorted by time, so the reload stops at the last loaded row or the first older one.
- **Rows read meanwhile.** A reload over several pages takes longer, so a row can be opened while it runs. A row that is read in the loaded list stays read. "Tandai semua dibaca" that succeeds while a load runs also covers the rows that load brings, because its pages may have been read before. The app does not flip those rows itself, since one may be newer than the request: one more silent reload asks the server.
- **After a failure.** Pesan re-reads on every return. Notifikasi reloads only when the count has changed, so a failure that keeps the old rows would leave the list behind. The next report tries again even with the same count.

A pull and a retry stay as they are.

### D6: A tap on the open section scrolls it to the top

Today this tap sets the value that is already set, so nothing happens. It belongs in this change because the change removes the quick way to the top that people have now: leave the section and come back. Material 3 asks for it, and it is how a user far down in Notifikasi reaches the new rows. It is new behaviour, so it has its own requirement. **Decided by the operator (2026-12-23)**: it ships in this change, without a reload and without a change of feed tab.

- The shell counts the taps on the open section and provides the count to the section content as a `CompositionLocal` (default null: no tap can mean this list). One helper next to `PinToTopOnPrepend`, called in `PostFeedList`, `NotificationList` and `ConversationRows`, scrolls when the count changes while it is composed. A list only records the first count it sees, so one that is composed later does not scroll. Screens pushed over the shell see the default.
- Two feeds can be composed at the same time, for example during a swipe. `HomeScreen` therefore passes the count only to the feed of the open tab and null to the others. Without this, a test showed the second feed scrolling along.
- *Alternative*: a plain parameter, the registered way to pass a shell value down. It would go through 18 function signatures, none of which uses it except the three lists. docs/11 § 2.3 records this exception.
- On Android, Compose does not offer TalkBack a click on a tab that is already selected, so TalkBack users do not get this shortcut. They can scroll as before; nothing depends on the tap. On the iPhone an accessibility press on the open bar item, the action VoiceOver sends, scrolls the section to its top (checked on the simulator; VoiceOver itself was not run).

### D7: What starts fresh

| Event | Result |
|---|---|
| Sign-out, expired session, another account | Fresh: the `HomeRoute` entry is removed, and Navigation 3 removes its saved state with it. No extra code. |
| Pull to refresh | As today: starts at the top, page 1 again. |
| The user's own new post | Nearby and Global load page 1 again, as today. A place within those 30 posts is kept; one further down ends at the last of them (below). |
| New search in Pesan | As today: the list goes through its loading state and starts at the top. The search text itself is already kept. |
| Changed radius | As today: the list stays on screen while it reloads. |
| Loading, empty or error state on screen | As today: the next list starts at the top. |
| Rotation and other configuration changes | Everything is kept, hidden sections included. |
| Android process death | Android restores the saved numbers, as it already does for the open section. The lists load page 1 again, so a position further down ends at the last loaded row. |

**After an own post.** Both feeds reload only page 1 when the reload key changes. The feed that is open while posting already ends at post 30 that way; with kept positions the same now happens to the other one, which used to start at the top. A test with two loaded pages showed it: left at post 46, back at post 30; left at post 13, back at post 13. This is accepted and written into the spec. Two alternatives were not taken:

- *Reload every loaded page, as Notifikasi does (D5).* It keeps the place, but each own post would spend several pages of the hourly read budget (150 posts for a Free account), and two more ViewModels would change. A new notification has no such budget.
- *Open both feeds at the top.* The user sees their new post, but loses their place even when it is within the first 30 posts, and the rule for sections and feeds would get an exception.

**The read-limit notice.** A feed with the notice (`SoftLimit`) and one without it (`Content`) were drawn by two branches, each with its own list. A reload that crossed the soft limit therefore opened a new list at the top, whatever the user had been reading. The device check of the own post found it; the open feed had it before this change too. All three screens now draw both states through one branch (`WithPosts`), so it is one list with an optional first item. The notice has its own `PinToTopOnPrepend` call, so a user at the top sees it when it appears.

**At the very end of a feed.** The scroll-end trigger fires when the user arrives near the end, and is refused while a refresh is running. A user who was at the end of the old rows is at the end of the 30 new ones without scrolling there, so nothing asked for the next page until they scrolled up and back. `LoadMoreOnScrollEnd` now fires once more when the refresh is over. The review of the notice fix found it; the open feed had it before this change too.

### D8: Guest home and iPhone

The guest home has one section; its other bar items open the login sheet. Nothing to keep, no change. The iPhone runs the same shared code and gets the same behaviour. The section back handler stays off on iOS, so the edge swipe still does nothing on a section.

## Standards conformance

- Navigation: sections and feed tabs stay state, not routes (docs/11 § 2.3). § 2.3 gains where their screen state is kept (D1, D2), that a reload after a shell signal covers the loaded rows (D5), and the exception from D6.
- State: no new ViewModel state is exposed. Scroll positions stay in the UI layer.
- Lists: `PinToTopOnPrepend` stays the only prepend rule; `LoadMoreController` stays the only paging lifecycle.

**Layers (docs/12)**: mobile only. No wire field, no backend and no admin surface is involved, and nothing is deferred.

## Risks / Trade-offs

- [`LazyListState` saves an index, not the row's key] → a request that lands while its section is hidden shifts the position by the rows it adds or removes above, and after an error and a retry the new list opens at the old index. It needs a user who leaves within the second a re-read takes and a change in exactly that read. Accepted and written into the spec. Saving the row's key as well would need the position logic of all lists rewritten.
- [The conversation at the top of the screen itself gets a new message] → it moves to the top of the list and the view follows it. This already happens on return from a thread. Accepted.
- [Post images have no reserved height] → a position kept inside a tall image can be off until the image is drawn, as already happens after a pushed screen. Image posts are outside the staging scope; checked again when they return.
- [A reload far down in Notifikasi costs one request per loaded page] → only when the badge count changed, and as Pesan already does on every return.
