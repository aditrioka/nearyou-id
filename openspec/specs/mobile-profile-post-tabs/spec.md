# mobile-profile-post-tabs Specification

## Purpose
The mobile-profile-post-tabs capability is the `:mobile:app` post-list half of the profile screen (mockup frame 3). Below the profile header, the self profile shows "Postingan" and "Disukai" tabs, and an other-user profile shows only "Postingan" (Disukai is self-only, operator decision 2026-12-06). A `ProfilePostsApiClient` / `ProfilePostsRepository` seam maps the two `profile-post-lists` reads to one sealed outcome. A per-list `ProfilePostsViewModel` and a pure `ProfilePostsUiState` projection render the canonical loading, content, empty, error and private states on the shared `PostFeedList` and timeline controllers. Lists paginate and refresh on pull. A list refreshes once when it is shown after a screen resume, and opens when a follow makes a private profile readable. Cards reuse the shared like, reply, report and navigation actions. The viewer's own posts offer "Hapus postingan" through the shared `mobile-post-deletion` flow, and a confirmed delete re-reads the header post count.
## Requirements
### Requirement: A profile-posts data seam maps both list reads to one sealed outcome

`:mobile:app` SHALL have a `data/profile/ProfilePostsApiClient` and a `ProfilePostsRepository`, bound as Koin singletons with `single<ProfilePostsFlow> { get<ProfilePostsRepository>() }` on the shared bearer-authed `HttpClient`.

**Calls.**

- `loadUserPosts(userId, cursor)` issues `GET /api/v1/users/{userId}/posts`.
- `loadLikedPosts(cursor)` issues `GET /api/v1/user/liked-posts`.
- The optional `cursor` is a query parameter. Neither call sends an `X-Session-Id` header.

**Body.** The body SHALL be decoded with the existing `GlobalPostDto` element type (the shipped mixed-case wire), not a re-declared post DTO. That type declares no coordinate field, and neither the profile lists nor Global send coordinates.

**Outcome.** Each read SHALL map to exactly one member of a sealed `ProfilePostsOutcome`, keyed on the HTTP status:

| Response | Outcome |
|---|---|
| `200` | `Loaded(posts, nextCursor)` |
| `404` | `NotFound` |
| `403` whose `error.code` is `profile_private` | `Private` |
| `400` | `Error` |
| a terminal `401` (one that survived the `Auth` refresh) | `SessionExpired` |
| `5xx`, transport failure, an unparseable `200`, and any other status (including an auth-boundary `403 account_*`) | `NetworkError` |

- The `403` code is read only to tell the private gate apart from the auth-boundary `403` that every authed route can return.
- There SHALL be no generic wildcard into a success member.
- `CancellationException` SHALL be rethrown.
- The client SHALL NOT reimplement token attachment or refresh, and SHALL NOT log bodies.

#### Scenario: A 200 page decodes with the Global post wire
- **GIVEN** a MockEngine answering `GET /api/v1/users/u1/posts` with `200` and one post in the shipped `GlobalPostDto` shape, plus `"nextCursor": "c2"`
- **WHEN** `loadUserPosts("u1", null)` runs
- **THEN** the outcome is `Loaded` with that post AND `nextCursor = "c2"`

#### Scenario: The private gate and the constant not-found map to their own members
- **WHEN** the posts read answers `403 {"error":{"code":"profile_private"}}`, and separately `404 {"error":{"code":"user_not_found"}}`
- **THEN** the outcomes are `Private` and `NotFound` respectively

#### Scenario: An auth-boundary 403 is not the private state
- **WHEN** the posts read answers `403 {"error":{"code":"account_banned"}}`
- **THEN** the outcome is `NetworkError`, not `Private`

#### Scenario: The liked read hits the self-only path with the cursor
- **WHEN** `loadLikedPosts("c9")` runs
- **THEN** exactly one `GET /api/v1/user/liked-posts?cursor=c9` is issued AND no `X-Session-Id` header is sent

#### Scenario: Failures map to typed members and cancellation propagates
- **WHEN** the read answers `500`, then `400`, then a terminal `401`, then the transport throws, then the caller is cancelled
- **THEN** the outcomes are `NetworkError`, `Error`, `SessionExpired`, `NetworkError`, and the `CancellationException` is rethrown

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

### Requirement: A pure ProfilePostsUiState projection with the canonical list states

Each tab's state SHALL be a Compose-free `ProfilePostsUiState` produced by a pure `profilePostsUiState(outcome, isInitialLoad, deletedPostIds)` projection folded into the ViewModel's ONE `uiState` `StateFlow` via `combine(…).stateIn(viewModelScope, WhileSubscribed(5_000), Loading)`. The `deletedPostIds` input is `PostDeleteRepository.deletedPostIds`, and it SHALL be a REQUIRED `ProfilePostsViewModel` constructor parameter (no default).

The states SHALL be:

| State | When |
|---|---|
| `Loading` | initial load, or not yet loaded |
| `Content(posts)` | `Loaded` with posts left after the session-deleted filter |
| `Empty` | `Loaded` with no posts left, whether the server returned none or session deletions removed them all |
| `Private` | `Private` |
| `NotFound` | `NotFound` |
| `Error` | `NetworkError` or `Error` |
| `SessionRedirect` | `SessionExpired` |

- **Card model.** `Content` posts SHALL be the shipped PII-free `GlobalTimelinePost` projection (no `authorUserId`, no coordinates, no distance), reused with its card and post-detail mappers rather than copied. Author UUIDs stay on the raw outcome for the authorship gates.
- **Refresh.** A refresh SHALL keep the retained outcome projecting (no flash back to `Loading`). The refresh indicator is a separate `isRefreshing` flag.

#### Scenario: Projection covers every state
- **WHEN** the projection runs with `isInitialLoad = true`, then `Loaded` with posts, `Loaded` empty, `Private`, `NotFound`, `NetworkError`, and `SessionExpired`
- **THEN** it yields `Loading`, `Content`, `Empty`, `Private`, `NotFound`, `Error`, and `SessionRedirect` respectively

#### Scenario: Session-deleted posts are filtered and can empty the list
- **GIVEN** a `Loaded` outcome with posts P1 and P2
- **WHEN** the projection runs with `deletedPostIds = {P1}`, and again with `{P1, P2}`
- **THEN** the first yields `Content([P2])` AND the second yields `Empty`

#### Scenario: The card projection carries no author UUID or coordinates
- **WHEN** a `Content` state is inspected
- **THEN** its post type has no `authorUserId`, `latitude` or `longitude` field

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

### Requirement: Profile list cards reuse the shared feed actions with surface-specific kebabs

Profile list cards SHALL be the shared `PostCard`, and their actions SHALL reuse the shared seams.

**Shared actions.**

- **Open.** Tapping a card SHALL emit `onOpenPost` with a `PostDetailTarget`; the host pushes `PostDetailRoute` with `distanceM = null`.
- **Reply shortcut.** It SHALL emit `onOpenPostReply` (detail with the composer focused).
- **Like.** The inline like SHALL go through a per-ViewModel `InlineLikeController` over the shared `LikeFlow`. The Free like-cap dialog's Premium CTA SHALL open the paywall as `LIKE_CAP` through the hoisted `onActivatePremium`.
- **Author identity.** Tapping the author identity SHALL push that author's `ProfileRoute`, except when the author is the profile being shown, where it SHALL be a no-op.

**Kebab per surface.** Authorship SHALL be resolved in the ViewModel on the raw `GlobalPostDto.authorUserId` against the `SelfUserIdProvider` id, and SHALL fail closed: no kebab action while the self id is unresolved.

| Surface | Kebab items |
|---|---|
| Self Postingan | only "Hapus postingan" (the viewer's own posts) |
| Other-user Postingan | only "Laporkan". Blocking the profile owner stays on the profile header kebab, which pops back (`mobile-profile`). |
| Disukai | "Hapus postingan" on the viewer's own posts; "Laporkan" and "Blokir @{username}" on everyone else's |

**Shared controllers.**

- Report and block SHALL use per-ViewModel instances of the shared `TimelineReportController` / `TimelineBlockController`, with the shipped dialogs, copy and outcome mapping.
- A confirmed block in Disukai SHALL drop every loaded post by the blocked author.
- Dialogs and one-shot snackbars SHALL render through the shared `TimelineActionsOverlay`, mounted once in the list's `PullToRefreshBox`. The other-user overlay's `Scaffold` `SnackbarHost` keeps only the profile's own follow / block / report messages.

#### Scenario: Own posts offer only delete on the self Postingan tab
- **GIVEN** the self Postingan list with the viewer's post P
- **WHEN** the viewer opens P's kebab
- **THEN** the menu shows "Hapus postingan" AND shows neither "Laporkan" nor a block item

#### Scenario: Another user's Postingan cards offer only report
- **WHEN** the viewer opens the kebab of a card on another user's Postingan list
- **THEN** the menu shows "Laporkan" AND shows neither "Hapus postingan" nor a block item

#### Scenario: Disukai offers the full feed kebab
- **GIVEN** the Disukai list holds the viewer's own post P1 and another author's post P2
- **WHEN** the viewer opens each kebab
- **THEN** P1 offers only "Hapus postingan" AND P2 offers "Laporkan" and "Blokir @{username}"

#### Scenario: No kebab before the self id resolves
- **WHEN** a `ProfilePostsViewModel`'s self id is still unresolved
- **THEN** every delete, report and block action resolves to null

#### Scenario: Tapping a card opens post-detail with no distance
- **WHEN** the viewer taps a card in any profile list
- **THEN** `onOpenPost` is emitted with that post's id, content, city, author display identity and `distanceM = null`

### Requirement: Own-post delete from the profile lists uses the shared delete flow

Selecting "Hapus postingan" on a profile list card SHALL run the shipped `mobile-post-deletion` feed flow, unchanged:

- the shared `DeleteConfirmDialog` with the `post_delete_*` copy, where dismissing issues no request;
- confirming calls `PostDeleteRepository.delete` under `NonCancellable` through a per-ViewModel `TimelineDeleteController`;
- the card leaves immediately through the session-deleted set;
- a `NetworkError` brings the card back at its position with the one-shot `post_delete_failed` snackbar.

`:mobile:app` SHALL keep exactly one `delete("/api/v1/posts/$id")` call site and one delete controller class: the existing source guard holds. The header `postCount` is a read snapshot (like the follower counts). It SHALL NOT be adjusted locally on delete. Once the server confirms a delete (not on the optimistic removal, and not on a `NetworkError`), the screen SHALL silently re-read the profile header once, so the count reflects the deletion without a pull.

#### Scenario: Confirming removes the card before the server answers
- **WHEN** the viewer confirms deleting their post P from the self Postingan list
- **THEN** P is absent from the list's `uiState` before the backend answers AND exactly one `DELETE /api/v1/posts/{P}` is issued

#### Scenario: A failed delete restores the card with the failure snackbar
- **WHEN** that delete resolves `NetworkError`
- **THEN** P is listed again at its original index AND `post_delete_failed` is shown once

#### Scenario: A confirmed delete re-reads the profile header
- **WHEN** the server confirms deleting the viewer's post P from the self Postingan list
- **THEN** the profile header is re-read exactly once without the pull indicator AND the header `postCount` comes from that read, never from a local decrement

#### Scenario: A failed delete does not re-read the header
- **WHEN** a delete resolves `NetworkError`
- **THEN** no profile header re-read is issued for it

#### Scenario: Cancelling issues no request
- **WHEN** the viewer opens the delete dialog from a profile card and taps "Batal"
- **THEN** no `DELETE` request is issued AND the card remains

#### Scenario: The single-call-site source guard still holds
- **WHEN** the mobile source tree is inspected after this change
- **THEN** there is exactly one `delete("/api/v1/posts/$id")` call site and one `TimelineDeleteController` class

### Requirement: Profile post tabs copy, wiring and tests

**Copy.** All tab, empty, private and header copy SHALL come from `:shared:resources` in Bahasa Indonesia, and `SharedStringsCatalogTest` SHALL pass:

- the strings "Postingan", "Disukai", the three empty texts, "Profil ini privat", "Ikuti untuk melihat postingannya.";
- the stat labels;
- "Gabung %1$s %2$d";
- `month_short_jan` … `month_short_des`.

**Host wiring.** `ProfileScreen` SHALL take hoisted `onOpenPost`, `onOpenPostReply`, `onOpenProfile` and `onActivatePremium` callbacks, defaulted to no-ops. Both hosts SHALL wire them:

- the shell's Profil section (`AppShellScreen`);
- the `ProfileRoute` entry (`AppEntryProvider`), using the shared `PostDetailTarget.toRoute()` / `ProfileRoute` / `openPaywall` pushes.

**Tests.**

- **commonTest:** the API-client and repository mappings, the projection, and the ViewModel load / load-more / refresh / follow-change / kebab-gate / delete behaviour.
- **Robolectric** (`ProfileScreenTest`): tabs on self vs other, the private and empty states, and the own-post delete flow.
- **iOS flow harness:** the iOS flow harness's Koin defaults SHALL bind `ProfilePostsFlow`, so `:mobile:app:iosSimulatorArm64Test` stays green.

Every Robolectric screen test that composes `ProfileScreen` SHALL bind:

- a fake `ProfilePostsFlow`;
- `single<PostDeleteRepository> { FakePostDeleteBackend().repository }`;
- the shared like, report and block seams.

#### Scenario: Both hosts wire post navigation
- **WHEN** a card is tapped on the self profile (Profil section) and on an other-user `ProfileRoute`
- **THEN** each pushes a `PostDetailRoute` for that post onto the root stack

#### Scenario: The test layers exist and pass
- **WHEN** the mobile test suites run (`testDevDebugUnitTest`, `testDevReleaseUnitTest`, `iosSimulatorArm64Test`)
- **THEN** the profile-post-tabs commonTest, Robolectric and iOS flow tests pass, with `ProfileScreenTest` still in the Release-variant exclude list

### Requirement: Profile list cards show the Diedit label through the shared Global model

The profile post tabs (Postingan and Disukai) SHALL surface the `profile-post-lists` `editedAt` field without a tab-specific mapping. They decode each element as the shared mobile `GlobalPostDto` (which carries `editedAt: String? = null`), project it through `GlobalPostDto.toUi()` into `GlobalTimelinePost.editedAt`, and render it through `GlobalTimelinePost.toCardModel()`. The shared card renders or omits the "Diedit {relative time}" label per `mobile-post-card`. No profile list state, request, pagination or kebab behavior changes.

#### Scenario: An edited post in a profile tab shows the label

- **GIVEN** the profile posts read returns one post with `editedAt` and one without
- **WHEN** the Postingan tab renders them
- **THEN** exactly one card shows the "Diedit" label, the edited post's

### Requirement: Profile list cards show the Premium badge through the shared Global model

The profile post tabs (Postingan and Disukai) SHALL show the `profile-post-lists` `authorIsPremium` flag without a mapping of their own: they decode each element as the shared `GlobalPostDto`, project it through `GlobalPostDto.toUi()` and render it through `GlobalTimelinePost.toCardModel()`. The shared card shows or omits the badge per `mobile-post-card`. No profile list state, request, pagination or kebab behavior changes.

#### Scenario: The badge follows the author in a profile tab

- **GIVEN** a profile posts read that returns one post with `authorIsPremium = true` and one with `false`
- **WHEN** the tab renders them
- **THEN** exactly one card shows the badge, the first post's

