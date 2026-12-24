## ADDED Requirements

### Requirement: List states share one centered look

Every state of a list without rows (empty, failed, limit reached, no position, redirect) that this requirement covers SHALL be drawn by the shared list-state kit (`ui/components/ListStates.kt`): an optional icon in a `primaryContainer` circle, a bold title, a text in `onSurfaceVariant` and optional buttons, one below the other, centered in both directions in the space the list has. On a feed that is the space between the feed tabs and the bottom bar.

- A state has **one** string. Its first sentence is the title and the rest is the text; a string of one sentence is a title only. The kit SHALL expose both together as one text node with the whole string, so a screen reader reads it in one go and the string stays the one pinned in `docs/03-UX-Design.md`. A caller MAY pass a separate title instead.
- An icon is decorative. A state that fills a whole list SHALL show it inside two rings. A state below other items of a list, such as the profile's header, SHALL show the circle alone. A state without an icon starts with its title.
- The network error state SHALL show the "no connection" icon, `signin_error_network` and a `cta_retry` button on every covered list.
- When the content is higher than the space, for example at large text on a low screen, it SHALL scroll and nothing SHALL be cut off.

Covered are the three feeds, the guest home, the profile and its post lists, and every other list whose states already come from the kit. **Deferred:** search (`screens/search/SearchStates.kt`), the follow lists' redirect state, the blocked-users list, the edit history and the replies of a post draw their own states. They SHALL keep them until the change that redesigns their screen moves them to the kit and removes them from this paragraph.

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

### Requirement: One user row for every list of people

Every list of people in `:mobile:app` (followers, following, search suggestions, the new-message list) SHALL draw its rows with the shared `UserRow`: a 40 dp letter avatar, the bold display name with the Premium badge, the `@username` below it, an optional control at the end, 12 dp padding at the sides and a 1 dp line below. The whole row is the tap target, at least 56 dp high. Name and handle SHALL each stay on one line and SHALL give way to the badge and to the end control. No user id is passed to the row.

#### Scenario: A long name keeps the badge and the control

- **WHEN** a user row is rendered at 320 dp width and text scale 2.0 with a 50-character name, the Premium badge and an end control
- **THEN** the badge and the control are shown in full inside the row AND the name ends in an ellipsis on one line

#### Scenario: The row is one target

- **WHEN** the user taps the row outside its end control
- **THEN** the row's action runs once AND the control's action does not

## MODIFIED Requirements

### Requirement: Canonical list loading and refresh pattern

Every scrollable list surface in `:mobile:app` SHALL distinguish **initial load** (no content yet) from **refresh** (a reload while content already exists), and SHALL never display two progress indicators simultaneously:
- **Initial load** → a skeleton/placeholder presentation with at most one in-content progress indicator; the pull-to-refresh indicator is NOT shown. A list of **posts** SHALL show skeleton rows only: the shapes and heights of a post row (`mobile-post-card`), starting at the top of the list, with **no** spinner and **no** visible loading text. The rows together SHALL be one element for accessibility services, with the loading text as its text and an indeterminate progress. **Deferred:** search results keep the spinner with its visible text (`mobile-search`) until the change that redesigns Cari.
- **Refresh of existing content** → the pull-to-refresh indicator is shown over the **retained** content list; the list (the scrollable the gesture is attached to) MUST stay mounted, and the in-content initial-load indicator is NOT shown.

A `PullToRefreshBox`'s `isRefreshing` argument SHALL reflect the refresh-of-existing-content state only (not the initial load). The **empty, error, and rate-limit states** (the non-`Content` post-initial-load states) SHALL be rendered inside a scrollable container so the pull-to-refresh gesture remains available from them (a `PullToRefreshBox` requires a scrollable child to recognize the gesture). A refresh triggered from a non-`Content` state SHALL **retain that state** (it MUST NOT flip back to the initial-load skeleton) while showing the pull-to-refresh indicator.

#### Scenario: Pull-to-refresh is available from a non-Content state

- **GIVEN** a list surface in a non-`Content` post-load state (e.g. empty or error) with a counting fake
- **WHEN** the pull-to-refresh gesture is performed
- **THEN** the reload fetch is invoked (the empty/error state is rendered inside a scrollable so the gesture is recognized) AND the state remains the same non-`Content` state during the refresh (it does NOT flip to the initial-load skeleton), with the pull-to-refresh indicator shown

#### Scenario: Initial load shows one indicator, no pull-to-refresh spinner

- **WHEN** a list surface is in its initial-load state (no content yet)
- **THEN** the rendered tree shows the skeleton/loading presentation with a single in-content indicator (for posts: the skeleton itself) AND the `PullToRefreshBox` `isRefreshing` argument is `false`

#### Scenario: Refresh keeps content mounted and shows only the pull-to-refresh spinner

- **GIVEN** a list surface with loaded content
- **WHEN** a pull-to-refresh (or retry) reload is in flight
- **THEN** the content list remains mounted (the scrollable is not torn down) AND the `PullToRefreshBox` `isRefreshing` argument is `true` AND no separate in-content full-screen `CircularProgressIndicator` is rendered (exactly one progress indicator total)

#### Scenario: Posts load as rows without a spinner

- **WHEN** a post list other than the search results is in its initial-load state
- **THEN** there is no spinner AND exactly one node carries the loading text and an indeterminate progress AND a skeleton row with three lines of text is as high as a post with three lines of text, a city and no image, at text scale 1.0 and 2.0
