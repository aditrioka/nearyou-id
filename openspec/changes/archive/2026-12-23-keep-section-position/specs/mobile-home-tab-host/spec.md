## ADDED Requirements

### Requirement: A section returns as it was left

When the user leaves a bottom-nav section and returns to it, by a tap or by Android back, the section SHALL show what it showed when it was left:
- **Beranda**: the same feed tab, and each of the three feeds at its own scroll position;
- **Notifikasi** and **Pesan**: the same scroll position;
- **Profil**: the same tab (Postingan or Disukai) and the same scroll position.

A feed SHALL also keep its position while another feed tab is open and while a screen is pushed over the shell, whichever feed tab was open at that moment. Beranda left in the middle of a swipe or of a tab animation SHALL come back on the feed tab that was last at rest.

**New rows.** A list that gains rows above the kept position SHALL follow `mobile-design-system` § "A list stays pinned to the top when items are prepended": a user at the top sees the new row at the top, and a user further down stays on the row they were reading. The section badges tell the second user that something is new.

**How it is kept.** `AppShellScreen` SHALL wrap the section content in one `SaveableStateHolder` keyed by the name of the `Section`, and `HomeScreen` SHALL wrap each feed in another one keyed by the name of the `Tab` and created outside the pager. The key SHALL NOT be the enum value itself, because Android would then not restore the state after it has ended the process. Only saveable state is kept: a hidden section SHALL NOT stay in the composition. A hidden section therefore SHALL NOT request anything, hold a realtime subscription or mark anything as read because its position is kept, and the unread counts SHALL be re-read at the same moments as before.

**What starts fresh.** After a sign-out, an expired session or a new sign-in the shell SHALL open on Beranda with the Nearby feed at the top. A list that a loading, empty or error state replaces while its section is open, for example on a new search in Pesan, SHALL start at the top when rows are shown again. A pull to refresh and a changed radius SHALL behave as without this requirement.

**Accepted limit.** After the user's own new post, Nearby and Global hold their first page of 30 posts again (`mobile-post-creation`). A user further down than that comes back at the end of those 30 posts and SHALL be able to scroll on from there; a user within them stays on the post they were reading. The feed that was open while posting already behaves this way.

**Accepted limit.** A position is kept as a row number and an offset. If a request that was still running when the user left changes the list while its section is hidden, the section comes back at the same row number: off by the rows that were added or removed above it, or, after an error and a retry, at that row number of the new list. A change that lands while the section is open is not affected.

The guest home has one section and SHALL NOT change.

#### Scenario: Beranda keeps its feed tab and position
- **GIVEN** the Global feed tab scrolled down to a later post
- **WHEN** the user opens Notifikasi and taps Beranda
- **THEN** the Global feed tab is selected AND that post is the first visible one AND no feed was requested again

#### Scenario: Every feed keeps its own position
- **GIVEN** the Nearby and the Global feed each scrolled down to a different post, with Global open
- **WHEN** the user opens Pesan, returns to Beranda and selects Nearby
- **THEN** both feeds show the post they were left at

#### Scenario: A pushed screen keeps the feeds that were not open
- **GIVEN** the Nearby feed scrolled down and the Global feed open
- **WHEN** a screen is pushed over the shell and closed again, and the user selects Nearby
- **THEN** the Nearby feed shows the post it was left at

#### Scenario: Notifikasi, Pesan and Profil keep their position
- **GIVEN** each of the three sections scrolled down to a later row
- **WHEN** the user goes to Beranda and back to that section
- **THEN** the row it was left at is the first visible one

#### Scenario: A new conversation row appears above a kept position
- **GIVEN** Pesan left once at the top and once scrolled down, and a message that arrives in another conversation while Beranda is open
- **WHEN** the user returns to Pesan and its re-read lands
- **THEN** in the first case the conversation with the new message is fully visible at the top AND in the second case the first visible row has not changed

#### Scenario: Beranda left in the middle of a swipe
- **GIVEN** the feed pager between two tabs
- **WHEN** the user opens another section and returns to Beranda
- **THEN** the pager rests with no offset on the feed tab it was last at rest on AND the tab row selects that tab

#### Scenario: Hidden sections do no work
- **GIVEN** every section opened once and scrolled down
- **WHEN** the user stays on Profil
- **THEN** the feeds, the notifications list and the conversation list are not in the composition and issue no request AND nothing is marked as read AND leaving Notifikasi and leaving Pesan each re-read their own count exactly once

#### Scenario: A configuration change keeps the hidden sections
- **GIVEN** Beranda left on Global, scrolled down, and Notifikasi open
- **WHEN** the shell's saved state is saved and restored and the user returns to Beranda
- **THEN** the Global feed tab is selected at the post it was left at

#### Scenario: Android ends the app and the user comes back
- **GIVEN** Beranda left on Global, scrolled down, and Notifikasi open
- **WHEN** Android ends the process in the background and the user returns to the app
- **THEN** every saved section and feed is found under its name in the new process, so Notifikasi is open and Beranda returns on Global at the kept position, or at the end of the loaded posts if the new first page is shorter

#### Scenario: An own new post while a feed is scrolled down within its first page
- **GIVEN** the Global feed with two loaded pages, left at a post within the first 30, and the Nearby feed open
- **WHEN** the user publishes a post and selects Global
- **THEN** Global has loaded its first page again AND shows the post it was left at

#### Scenario: An own new post makes the read-limit notice appear or go away
- **GIVEN** the Global feed left at a post within its first 30, and the Nearby feed open
- **WHEN** the user publishes a new post, the reload of Global answers with `upsell.soft` changed, and the user selects Global
- **THEN** Global is at the same post
- **AND** a user who left Global at its very top sees the top again, with the notice first when it is shown

#### Scenario: An own new post while a feed is scrolled down past its first page
- **GIVEN** the Global feed with two loaded pages, left at a post past the first 30, and the Nearby feed open
- **WHEN** the user publishes a post and selects Global
- **THEN** Global has loaded its first page again AND is at the last post of that page AND scrolling on loads the next page

#### Scenario: A new session starts fresh
- **GIVEN** Beranda left on Global, scrolled down
- **WHEN** the user signs out and an account signs in
- **THEN** the shell opens on Beranda with the Nearby feed at the top

#### Scenario: The iPhone keeps sections the same way
- **GIVEN** the shell on iOS with Global open and scrolled down
- **WHEN** the user opens Profil and taps Beranda
- **THEN** the Global feed tab is selected at the post it was left at

### Requirement: A tap on the open section scrolls it to the top

A tap on the bottom-nav item of the section that is already open SHALL scroll the list on screen to its top with an animation. On Beranda this is the list of the open feed tab: the feed tab SHALL NOT change and the other feeds SHALL keep their position. On Profil the top is the profile header. The tap SHALL NOT request anything, reset paging or mark anything as read. A section that shows no list (loading, empty, error) SHALL ignore it, and so SHALL a list that is already at its top.

The request SHALL reach only a list that is on screen at the time of the tap: a feed or section opened later SHALL NOT scroll because of it. A tap on another section SHALL open that section as it was left (§ "A section returns as it was left"). The guest home SHALL NOT change.

#### Scenario: The open section scrolls to its top
- **GIVEN** Notifikasi, Pesan and Profil in turn, each scrolled down
- **WHEN** the item of the open section is tapped
- **THEN** its list is at the top AND no request was issued

#### Scenario: Beranda scrolls only the open feed
- **GIVEN** the Nearby and the Global feed both scrolled down, with Global open
- **WHEN** Beranda is tapped
- **THEN** the Global feed is at the top and still selected AND the Nearby feed, selected next, shows the post it was left at

#### Scenario: A tap that opens a section does not scroll it
- **GIVEN** Pesan scrolled down and left for Notifikasi, whose item was then tapped twice
- **WHEN** Pesan is tapped once
- **THEN** Pesan shows the row it was left at

#### Scenario: A section without a list ignores the tap
- **GIVEN** Notifikasi showing its empty state
- **WHEN** Notifikasi is tapped
- **THEN** the empty state stays AND no request was issued

## MODIFIED Requirements

### Requirement: Android back from a section returns to Beranda

On Android, when the Notifikasi, Pesan or Profil section is selected and `HomeRoute` is the top entry of the root back stack, system back (button or gesture) SHALL select the Home section through the same state change as a tap on Beranda, and SHALL NOT leave the app. The unread counts are therefore re-read exactly as on a tap: leaving Notifikasi reads the notification count, leaving Pesan the chat count, leaving Profil neither. Back SHALL always go to Home, never to a previously visited section, and Home comes back as it was left, as after a tap (§ "A section returns as it was left"). With the Home section selected, the shell SHALL NOT handle back, whichever feed tab is open, so the system leaves the app.

The shell's handler SHALL be a `NavigationBackHandler` (docs/11 § 2.3) that is enabled only in that case. A screen pushed over the shell SHALL receive back first, also while it is still opening. Once it is closing, `HomeRoute` is the top entry again and back acts on the section. A sheet, a dialog, the open keyboard and any back handling inside a section SHALL also go before the shell.

On iOS the shell SHALL NOT handle back, so the start-edge swipe does not change the section. The guest home has one section and SHALL NOT handle back either: back closes its login sheet if one is open and leaves the app otherwise.

#### Scenario: Back on each section selects Beranda, then leaves the app
- **GIVEN** the shell on Android with nothing pushed on top
- **WHEN** back is pressed on Notifikasi, on Pesan and on Profil
- **THEN** each time the Home section is selected and the app is not left AND **WHEN** back is pressed again **THEN** the app is left

#### Scenario: Back returns to Beranda as it was left
- **GIVEN** Beranda left on the Global feed tab, scrolled down, for Notifikasi
- **WHEN** back is pressed
- **THEN** the Global feed tab is open AND its first visible post is the one it was left at

#### Scenario: Back on Beranda leaves the app from every feed tab
- **GIVEN** the Home section with the Global feed tab open
- **WHEN** back is pressed
- **THEN** the app is left AND the feed tab does not change first

#### Scenario: Back re-reads the counts like a tap
- **WHEN** back leaves Notifikasi, Pesan and Profil in turn
- **THEN** the first re-reads only the notification count once, the second only the chat count once, and the third neither

#### Scenario: A pushed screen goes first, also while it opens
- **GIVEN** the Profil section and a screen pushed over the shell from it
- **WHEN** back is pressed while the pushed screen's opening animation runs, and separately after it has ended
- **THEN** the pushed screen closes and Profil is still selected

#### Scenario: Back while a pushed screen closes acts on the section
- **GIVEN** the Profil section and a pushed screen whose closing animation runs
- **WHEN** back is pressed
- **THEN** the Home section is selected and the app is not left

#### Scenario: iOS sections ignore back
- **GIVEN** the shell on iOS with the Profil section selected
- **WHEN** a back event reaches the window's navigation event dispatcher
- **THEN** Profil is still selected and the shell has not consumed the event

#### Scenario: The guest home does not handle back
- **GIVEN** the guest home with no sheet open
- **WHEN** back is pressed
- **THEN** the app is left
