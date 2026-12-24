## MODIFIED Requirements

### Requirement: Each list state renders below the header with the right copy

The tab's state SHALL render as a list item below the header and tab row, with all copy from `:shared:resources`. Each non-`Content` state SHALL use the list-state kit's **in-list body** (`ListLoadingContent` / `ListMessageContent` / `ListErrorContent`, `ui/components/ListStates.kt`). The full-screen wrappers (`ListLoadingState` etc.) cannot sit inside a list item, because their `ListScrollableState` is itself a `LazyColumn`. The bodies are the same composables those wrappers render, so the two presentations cannot drift.

- `Loading` → the shared loading skeleton (`ListLoadingContent` with the skeleton);
- `Content` → `PostCard`s via `PostFeedList`, with the canonical `LoadMoreFooter`;
- `Empty`, with an icon and per-surface copy:
  - self Postingan → the write icon, "Kamu belum membuat postingan.";
  - other-user Postingan → the write icon, "Belum ada postingan.";
  - Disukai → the heart icon, "Postingan yang kamu sukai akan muncul di sini.";
- `Private` → the lock icon, "Profil ini privat" with the body "Ikuti untuk melihat postingannya.";
- `NotFound` → the shipped `profile_not_found` copy;
- `Error` → the shared network-error copy with a retry control that reloads the list;
- `SessionRedirect` → the neutral `timeline_session_redirect` copy with no retry.

The profile header SHALL stay rendered in every list state.

Every state other than `Content` and `Loading` SHALL be centered vertically in the space between the header (or its tab row) and the bottom edge of the list. When header and state together are higher than the screen, the state SHALL follow the header with 16 dp above it and the list SHALL scroll, so its button can always be reached. The loading rows start directly below the header.

#### Scenario: An empty self list shows its own copy under the header
- **GIVEN** a self profile whose posts read is `Loaded` with no posts
- **WHEN** the screen renders the Postingan tab
- **THEN** the header and "Kamu belum membuat postingan." are both shown

#### Scenario: A gated private profile shows the private state
- **GIVEN** an other-user profile whose posts read is `Private`
- **WHEN** the screen renders
- **THEN** the header (with the follow control) and "Profil ini privat" are shown AND no post card is rendered

#### Scenario: An error state retries the list only
- **GIVEN** a list in the `Error` state
- **WHEN** the viewer taps the retry control
- **THEN** that list's first page is requested again AND the profile header is not re-requested by the tap

#### Scenario: An empty list is centered in the space that is left
- **GIVEN** a self profile whose posts read is `Loaded` with no posts, on a screen 800 dp high
- **WHEN** the screen renders the Postingan tab
- **THEN** the distance from the tab row to the top of the empty state equals the distance from its bottom to the bottom edge of the list, within 1 dp

#### Scenario: A failed list can always be retried
- **GIVEN** a self profile whose posts read is `Error`, at text scale 2.0 on a screen 360 dp high
- **WHEN** the viewer scrolls to the end of the list
- **THEN** the retry button is in view AND works

### Requirement: The self profile has Postingan and Disukai tabs; other profiles have only Postingan

Below the profile header (`mobile-profile`), `ProfileScreen` SHALL render the user's posts.

**Self profile** (`isSelf = true`):

- it SHALL render a 48 dp tab row with the look of the feed tabs (`mobile-design-system` § "Bottom-bar icons and tab labels are readable in both states"): an indicator as wide as its label and one line along the bottom, with two tabs, "Postingan" (selected initially) and "Disukai";
- the Postingan tab lists the caller's posts (`loadUserPosts(selfId)`);
- the Disukai tab lists the caller's liked posts (`loadLikedPosts`);
- the selected tab SHALL survive recomposition and configuration change (`rememberSaveable`). It SHALL also survive leaving the Profil section and returning (`mobile-home-tab-host` § "A section returns as it was left"); each tab's ViewModel and loaded list are retained.

**Other-user profile** (`isSelf = false`):

- it SHALL render only the Postingan list for that user, with no "Disukai" tab;
- it SHALL NEVER issue a liked-posts request ("Disukai" is self-only, operator decision 2026-12-06).

**Layout and loading.**

- The header, the tab row and the list SHALL scroll as one list. The header is passed through the shared `PostFeedList` header slot, not nested scrolling. On another user's profile a 1 dp line stands between the header and the list.
- The Disukai list SHALL be created and loaded only when its tab is first selected.
- Switching tabs SHALL keep each tab's loaded list (no refetch on switch).
- Each tab's list SHALL be owned by its own `ProfilePostsViewModel`, obtained via `viewModel(key = …)` in the profile's Nav3 entry, so it lives and clears with that entry (`docs/11` § 2.2).
- The list is loaded only once the profile itself has loaded. A not-found or error profile renders the shipped `mobile-profile` phase with no tabs.

#### Scenario: The self profile shows both tabs and starts on Postingan
- **GIVEN** a loaded self profile
- **WHEN** `ProfileScreen` renders
- **THEN** a tab row with "Postingan" and "Disukai" is shown, "Postingan" is selected, AND exactly one `loadUserPosts(selfId)` and no `loadLikedPosts` call has been made

#### Scenario: Selecting Disukai loads the liked list once
- **GIVEN** the self profile on the Postingan tab
- **WHEN** the viewer selects "Disukai", then "Postingan", then "Disukai" again
- **THEN** exactly one `loadLikedPosts(null)` call is made AND the Postingan list is not re-requested

#### Scenario: Another user's profile has no Disukai tab
- **GIVEN** a loaded other-user profile
- **WHEN** `ProfileScreen` renders
- **THEN** no "Disukai" tab exists in the tree, that user's posts are listed, AND no `loadLikedPosts` call is ever made

#### Scenario: The selected tab survives a section change
- **GIVEN** the Profil section with "Disukai" selected
- **WHEN** the user opens Beranda and returns to Profil
- **THEN** "Disukai" is still selected AND its list is shown without a loading state
