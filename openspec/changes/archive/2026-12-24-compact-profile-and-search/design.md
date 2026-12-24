## Context

The kit for this redesign exists: `NearYouTopBar`, `UserRow`, `PostCard`, `PostFeedList` and `ListStates` (`docs/11` § 2.1). This change puts four screens on it.

What must keep working: the kept position of each section and list, the tap on an open bottom-bar item that scrolls to the top, pull to refresh from every state, the counts and the joined date at 200% text (PR 753), one retry for a failed profile and one for a failed list, and Settings from the Profil section in every state.

## Goals / Non-Goals

**Goals:** the approved look of Profil, Edit Profil, Pengikut/Mengikuti and Cari, on the shared components.

**Non-Goals:** the post row and the like count (`flat-post-screens`), chat and notifications (`flat-chat-and-notifications`), Settings (`compact-settings-signin`), tablet columns, any new data from the server.

## Decisions

### D1: The name moves into the bar by list position, not by pixels

The header becomes two list items: avatar, actions and name first, then handle, bio, place and counts. The name is out of view exactly when the first visible item is no longer the first one, so `derivedStateOf { listState.firstVisibleItemIndex > 0 }` decides who shows the name. There is no measured offset that can disagree with the layout at another text size, and the name can never be on the screen twice.

On the own profile the bar lies over the list and fades. A bar that took space would move the list under the finger at the moment it appears. On another user's profile the bar is always there and only its title changes.

*Alternative:* a collapsing `TopAppBarScrollBehavior`. It works on heights, needs the nested scroll of the list, and shows the title while the name is still half visible. Rejected.

`PostFeedList` owns its list state today. It gets an optional parameter for it, with the current value as the default.

### D2: The kebab moves to the bar, its dialogs up with it

Blokir and Laporkan act on the profile, and the mockup has them in the bar. The two dialogs and their open flags move from the loaded content to the level that draws bar and content. The kebab appears with the loaded profile, since "Blokir @name" needs the name.

### D3: States are centered by the list's own arrangement

A state in a profile is an item of the list, so it cannot fill the height that is left. `LazyColumn` applies its vertical arrangement only when the items are lower than the viewport. A small `Arrangement.Vertical` stacks the items from the top and centers the last content item in the rest. When header and state are higher than the screen, the list scrolls as before. No height is measured or passed down.

*Alternative:* `Modifier.fillParentMaxHeight()` for the state. It makes the state as high as the whole list, so it sits below the middle and every empty profile scrolls. Rejected.

### D4: Counts are text that wraps, not columns that shrink

In columns, three labels had to share one size to stay readable at 200%. As one `FlowRow` of count-and-label pairs, a pair that does not fit moves to the next line in its full size. The shared label size stays for the Notifikasi title, which still needs it.

The pairs for Mengikuti and Pengikut stay buttons with their content descriptions and 48 dp targets. The targets reach above and below the text line, where nothing else can be tapped.

### D5: The follow lists read their owner's name

`FollowListRoute` carries the user id and the tab, and no name. The screen's ViewModel already has `ProfileFlow` for the follow button, so it reads the profile once when it opens and puts the display name in the bar. A failed read leaves the title empty and shows nothing else, because the lists are what the user came for.

*Alternative:* the name as a route argument. It would spare one read but would change the shared routes and both callers, and a list opened after a rename would show the old name. Rejected.

### D6: One pill button

"Ikuti"/"Mengikuti", "Edit Profil" and "Simpan" are the same button in two looks. `PillButton(text, onClick, modifier, enabled, filled)` is that button, and `FollowToggle` becomes a call to it. Its height follows the text size, because a fixed height cuts the label at 200%.

`compact-settings-signin` carries the same file, byte for byte, so the two changes merge without a second button.

### D7: Flat fields in the editor

Material's fields have a fixed inner layout with the label inside the outline. The mockup has label and counter on one line above the text. The two fields are `BasicTextField`s in one private composable: label, counter, hint, text and a line that shows focus and error. Label and counter are merged into the field for screen readers, and a field in error also says what is wrong. The rules for limits, saving and errors do not change.

### D8: The search field is its own bar; search states and the block of users

`NearYouTopBar` is 48 dp high at every text size. The field needs 64 dp at 200%, so in that bar its text would be cut. The field stands at the top of the section by itself, with the same height as the bar at normal text size and the same line below it, and grows with the text.

The block of up to five matching users keeps its own scroll and its limit of half the height, so results, retry and upsell always keep the other half. The state below it is centered in what is left. The copy for no results now names posts. It is the only new wording in this change. While results load, Cari shows the grey post rows of the feeds, which its own spinner waited for this change to become.

## Standards conformance

- **Pattern Registry (`docs/11` § 4):** bars, rows of people, posts and list states use the registered components. New entries: `PillButton` and `TextTabRow` (the look of the feed tabs without their hiding bar, for the profile and the follow lists), registered in § 2.1 and § 2.8 with their users. Cari is the one section whose bar is not `NearYouTopBar` (D8). Four private copies of list states in `screens/followlist` and `screens/search` go.
- **State (`docs/11` § 2.2):** one new field in `FollowListUiState`. No event bus, no new ViewModel.
- **Strings:** all from `:shared:resources`. Two keys go, one is reworded, none is new.
- **Both platforms:** common Compose code without 1.12-only APIs (Android stays on 1.11).

## Layers (`docs/12`)

Mobile only. Server and admin need nothing: the profile read already carries city, join date, counts and Premium, and the search read already carries the author's identity. No layer is deferred.

## Preflight

**Human-required tasks:** none. No credential, dashboard, provisioning or store step. The final look on an iPhone is checked for the whole redesign at once, after the last change of it.

**Cohesion:** no gap. Deep links and routes keep their shape.

**Tests:**

| What | Where |
|---|---|
| Header layout, bars, kebab, counts at 200%, centering | `ProfileScreenTest` (Robolectric) |
| Owner's name, states, follow button | `FollowListScreenTest`, `FollowListViewModelTest` |
| Fields, hint, counters at 200% | `EditProfileScreenTest` |
| Field as the bar, rows, states, gate | `SearchScreenTest` |
| Button height and target | `PillButtonTest` |
| Kept position, tap on the open item | `AppShellScreenTest` |
| Kotlin/Native | the existing iOS flow tests of the four screens |
| Look in light, dark, 100% and 200% | emulator, before and after |

## Risks / Trade-offs

- **The own profile has no title.** A screen reader hears the name as the first heading instead. The bottom bar still names the section.
- **One more read for the follow lists.** It is the profile read that the screen before it just made, and it runs beside the list read.
- **Two sessions need the same search field.** It is built once, in the other change, and this one uses it unchanged.
- **"Ikuti" changes on post detail too.** That is intended: one button, one look. Only that sentence of the post-detail spec changes here.
