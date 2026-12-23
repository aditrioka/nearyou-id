## ADDED Requirements

### Requirement: Android back from a section returns to Beranda

On Android, when the Notifikasi, Pesan or Profil section is selected and `HomeRoute` is the top entry of the root back stack, system back (button or gesture) SHALL select the Home section through the same state change as a tap on Beranda, and SHALL NOT leave the app. The unread counts are therefore re-read exactly as on a tap: leaving Notifikasi reads the notification count, leaving Pesan the chat count, leaving Profil neither. Back SHALL always go to Home, never to a previously visited section, and Home opens on its default feed tab, as after a tap. With the Home section selected, the shell SHALL NOT handle back, whichever feed tab is open, so the system leaves the app.

The shell's handler SHALL be a `NavigationBackHandler` (docs/11 § 2.3) that is enabled only in that case. A screen pushed over the shell SHALL receive back first, also while it is still opening. Once it is closing, `HomeRoute` is the top entry again and back acts on the section. A sheet, a dialog, the open keyboard and any back handling inside a section SHALL also go before the shell.

On iOS the shell SHALL NOT handle back, so the start-edge swipe does not change the section. The guest home has one section and SHALL NOT handle back either: back closes its login sheet if one is open and leaves the app otherwise.

#### Scenario: Back on each section selects Beranda, then leaves the app
- **GIVEN** the shell on Android with nothing pushed on top
- **WHEN** back is pressed on Notifikasi, on Pesan and on Profil
- **THEN** each time the Home section is selected and the app is not left AND **WHEN** back is pressed again **THEN** the app is left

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

### Requirement: Feed tab labels stay whole on one line at every text size

Each label of the Home feed tab row (Sekitar, Mengikuti, Global), which the guest home shares, SHALL stay on one line at every system font size, and no word SHALL be broken. When a label at its scaled size does not fit its tab, all three SHALL shrink together to the largest single size at which every one fits, never below the size the label has at the normal font scale; only a label that does not fit even there SHALL end in an ellipsis. At a font scale below 1.0 the labels SHALL have their scaled size, so they follow the smaller setting too. This is the rule and the implementation of the bottom bar labels (§ "Bottom navigation is a top-level section shell (Home / Notifikasi / Pesan / Profil)"). At the normal font scale the row SHALL keep the `titleSmall` size and its layout.

#### Scenario: The labels are whole at the largest font size
- **GIVEN** the feed tab row at a width of 360 dp
- **WHEN** it is composed at font scale 2.0
- **THEN** each label is one line without an ellipsis AND all three have the same font size, above their size at font scale 1.0 and below their scaled size

#### Scenario: The labels follow a font scale below 1.0
- **WHEN** the row is composed at a width of 360 dp and font scale 0.85
- **THEN** all three labels have the `titleSmall` size scaled by 0.85, not their size at font scale 1.0

#### Scenario: The labels keep their size at the normal font scale
- **WHEN** the row is composed at a width of 360 dp and font scale 1.0
- **THEN** all three labels have the `titleSmall` size
