## MODIFIED Requirements

### Requirement: List states share one centered look

Every state of a list without rows (empty, failed, limit reached, no position, redirect) that this requirement covers SHALL be drawn by the shared list-state kit (`ui/components/ListStates.kt`): an optional icon in a `primaryContainer` circle, a bold title, a text in `onSurfaceVariant` and optional buttons, one below the other, centered in both directions in the space the list has. On a feed that is the space between the feed tabs and the bottom bar.

- A state has **one** string. Its first sentence is the title and the rest is the text; a string of one sentence is a title only. The kit SHALL expose both together as one text node with the whole string, so a screen reader reads it in one go and the string stays the one pinned in `docs/03-UX-Design.md`. A caller MAY pass a separate title instead.
- An icon is decorative. A state that fills a whole list SHALL show it inside two rings. A state below other items of a list, such as the profile's header, SHALL show the circle alone. A state without an icon starts with its title.
- The network error state SHALL show the "no connection" icon, `signin_error_network` and a `cta_retry` button on every covered list.
- When the content is higher than the space, for example at large text on a low screen, it SHALL scroll and nothing SHALL be cut off.

Covered are the three feeds, the guest home, the profile and its post lists, and every other list whose states already come from the kit. **Deferred:** the blocked-users list, the edit history and the replies of a post draw their own states. They SHALL keep them until the change that redesigns their screen moves them to the kit and removes them from this paragraph.

#### Scenario: The first sentence is the title

- **WHEN** a state with "Area kamu belum ramai. Sementara lihat dari seluruh Indonesia dulu?" is rendered
- **THEN** "Area kamu belum ramai" is drawn as the title without a period AND "Sementara lihat dari seluruh Indonesia dulu?" is drawn below it AND one node carries the whole string as its text

#### Scenario: A state is centered between the tabs and the bottom bar

- **WHEN** the empty or the failed state of a feed is shown on Beranda, with the bars shown
- **THEN** the distance from the feed tabs to the top of its content equals the distance from the bottom of its content to the bottom bar, within 1 dp

#### Scenario: A profile that failed to load can always be retried

- **WHEN** a profile fails to load at text scale 2.0 on a screen 360 dp high
- **THEN** the retry button can be scrolled into view AND tapped

#### Scenario: A state scrolls when it does not fit

- **WHEN** the failed state is shown at text scale 2.0 in a space 300 dp high
- **THEN** the retry button can be scrolled into view AND tapped

## ADDED Requirements

### Requirement: Small actions share one pill button

A small text action beside other content (Ikuti / Mengikuti, Edit Profil, Simpan in a top bar) SHALL be the shared `PillButton` (`ui/components/PillButton.kt`): one bold line of text, 16 dp padding at the sides, 36 dp high at normal text size and higher with larger text so the label is never cut, a touch target of at least 48 dp, and one of two looks: filled in `primary`, or outlined.

#### Scenario: The label is whole at the largest text size

- **WHEN** a pill button is shown at font scale 2.0
- **THEN** the button is at least as high as its label AND the label is one line without an ellipsis

#### Scenario: The height and the touch target at normal text size

- **WHEN** a pill button is shown at font scale 1.0
- **THEN** it is 36 dp high AND its touch target is at least 48 dp high
