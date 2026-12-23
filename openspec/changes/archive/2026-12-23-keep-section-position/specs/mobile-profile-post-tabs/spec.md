## MODIFIED Requirements

### Requirement: The self profile has Postingan and Disukai tabs; other profiles have only Postingan

Below the profile header (`mobile-profile`), `ProfileScreen` SHALL render the user's posts.

**Self profile** (`isSelf = true`):

- it SHALL render an M3 `SecondaryTabRow` with two tabs, "Postingan" (selected initially) and "Disukai";
- the Postingan tab lists the caller's posts (`loadUserPosts(selfId)`);
- the Disukai tab lists the caller's liked posts (`loadLikedPosts`);
- the selected tab SHALL survive recomposition and configuration change (`rememberSaveable`). It SHALL also survive leaving the Profil section and returning (`mobile-home-tab-host` § "A section returns as it was left"); each tab's ViewModel and loaded list are retained.

**Other-user profile** (`isSelf = false`):

- it SHALL render only the Postingan list for that user, with no "Disukai" tab;
- it SHALL NEVER issue a liked-posts request ("Disukai" is self-only, operator decision 2026-12-06).

**Layout and loading.**

- The header, the tab row and the list SHALL scroll as one list. The header is passed through the shared `PostFeedList` header slot, not nested scrolling.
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

### Requirement: Profile lists paginate, refresh on pull and resume, and follow the follow state

Each `ProfilePostsViewModel` SHALL:

- **Load more** through the shared `LoadMoreController`: the scroll-end trigger appends the next page into the retained outcome, the footer shows a spinner or a non-destructive retry, and nothing is requested past the end.
- **Reload on pull.** The profile SHALL be wrapped in a `PullToRefreshBox`. A pull SHALL re-read the profile header and reload the selected tab's first page (resetting paging), with `isRefreshing` driving the indicator.
- **Refresh on resume.** On `ON_RESUME` the shown tab's list SHALL re-request its first page silently: the content stays mounted, with no indicator. A like given elsewhere therefore appears in Disukai on return.
  - A tab not shown at a resume SHALL refresh the same way the next time it is shown, once per resume. Returning to the Profil section counts as a resume: the tab that is shown refreshes at once, the other one when it is next shown. `ProfileViewModel` SHALL expose a read-only `resumeEpoch: StateFlow<Int>`, bumped on every screen `ON_RESUME`, as the list ViewModels' sibling-VM input (docs/11 § 2.2).
  - A tab switch with no resume in between SHALL read nothing, and a list created after the resume starts fresh with no extra read.
  - It SHALL be skipped once load-more has appended a page, so returning from post-detail keeps the loaded pages and the scroll position. Pull-to-refresh still resets the list.
  - It SHALL also be skipped while a read is in flight (the first `ON_RESUME` lands during the initial load): that read is already fresh.
- **One read at a time.** A pull or follow-driven re-read requested while a read is in flight SHALL run once that read lands, never in parallel.
- **Follow the follow state.** On an other-user profile, a change of the viewer's **settled** follow of the owner, after the first observed value, SHALL reload the Postingan list. A follow therefore opens a gated private list, and an unfollow re-gates it.
  - "Settled" means the follow state while no follow toggle is in flight. `ProfileUiState.followedByViewer` is optimistic and flips before the POST lands.
  - A follow change the server accepted SHALL also re-read the profile header once, silently, keeping the settled follow state. The header city is follower-gated, so it appears on follow and leaves on unfollow. A failed toggle re-reads nothing.
  - `ProfileViewModel` SHALL expose it as a read-only `settledFollowedByViewer: StateFlow<Boolean?>` (null until the profile loads), passed to the list ViewModel as a REQUIRED `viewerFollows` constructor input (no default; the self lists pass `flowOf(null)`): the registered sibling-VM `StateFlow` input (docs/11 § 2.2).

#### Scenario: Scrolling to the end loads the next page
- **GIVEN** a Postingan list whose first page returned 30 posts and `nextCursor = "c2"`
- **WHEN** the list is scrolled to its end
- **THEN** exactly one `loadUserPosts(userId, "c2")` is issued AND its posts are appended after the first 30

#### Scenario: A resume refresh keeps the list mounted
- **GIVEN** a loaded Disukai list
- **WHEN** the screen resumes and the refresh returns a page with one new liked post
- **THEN** the state never passes through `Loading` AND the new post is listed

#### Scenario: A resume after paging keeps the loaded pages
- **GIVEN** a Postingan list with 30 posts on page 1 and 5 more appended by load-more
- **WHEN** the screen resumes
- **THEN** no list request is issued AND the 35 posts stay listed

#### Scenario: Each tab refreshes once after the section re-enters
- **GIVEN** both lists loaded and "Disukai" selected, after which the user leaves the Profil section and returns
- **WHEN** the section is shown again, then the viewer selects "Postingan", then "Disukai", then "Postingan" again
- **THEN** exactly one `loadLikedPosts(null)` is issued on the return and its new page is listed, the Postingan list is re-read exactly once when it is first shown and not before, AND the later tab switches issue no read

#### Scenario: A resume during the initial load issues no second read
- **GIVEN** a Postingan list whose first-page read is still in flight
- **WHEN** the screen resumes
- **THEN** exactly one first-page request is issued in total

#### Scenario: Following a private user loads their posts
- **GIVEN** an other-user profile whose posts read was `Private`, and the next posts read will return 2 posts
- **WHEN** the viewer taps follow and the follow settles as followed
- **THEN** no list request is issued while the follow is in flight, AND the Postingan list is reloaded once the follow settles AND renders the 2 posts

#### Scenario: Following a private user re-reads the header city
- **GIVEN** an other-user profile read with no `locationCity` (gated), and the next profile read will return `locationCity = "Jakarta Pusat"`
- **WHEN** the viewer taps follow and the follow settles as followed
- **THEN** exactly one silent profile re-read is issued, the header shows "Jakarta Pusat", AND the follow control stays followed; a failed follow issues no re-read
