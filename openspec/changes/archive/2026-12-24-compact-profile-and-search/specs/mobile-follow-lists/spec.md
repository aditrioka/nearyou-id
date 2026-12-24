## MODIFIED Requirements

### Requirement: FollowListScreen renders a tabbed Pengikut / Mengikuti surface

The mobile app SHALL ship a composable `FollowListScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/followlist/FollowListScreen.kt`) that renders, under `NearYouTheme` (light/dark), a **single screen with two tabs** — **Pengikut** (followers) and **Mengikuti** (following) — as a 48 dp tab row (text-only, the look of the feed tabs per `mobile-design-system`: an underline indicator as wide as its label; NO icon, NO dot) whose body is a **swipeable `HorizontalPager`** synced to the tab row (the shipped Home feed-tabs idiom). Each pager page hosts the paginated member list for its side (`mobile-post-card`-style identity rows, per § "FollowList rows render the embedded profile summary and tap through to ProfileRoute"). The screen is a **root-stack overlay** reached via `FollowListRoute` (per § "FollowListRoute is a serializable NavKey carrying userId and initialTab"): it owns a `NearYouTopBar` with a back arrow (`cta_back`, icon only) and it is NOT an inset-free shell section. The bar's title SHALL be the display name of the user whose lists are shown, read once through `ProfileFlow.loadProfile(userId)` when the screen opens; until that read answers, and when it fails, the bar SHALL have no title, and the lists SHALL NOT wait for it. No hardcoded UI string literal SHALL appear in the screen source.

#### Scenario: Screen renders two labelled feed tabs over a pager

- **WHEN** `FollowListScreen` is composed under `NearYouTheme` (with fakes for both lists)
- **THEN** the tree contains a tab row with exactly two selectable text-only tabs whose labels resolve from `stringResource` (Pengikut / Mengikuti) AND a `HorizontalPager` body, AND a back affordance in the overlay's own top bar

#### Scenario: Swiping the pager moves the selected tab and vice versa

- **GIVEN** `FollowListScreen` composed with the Pengikut tab selected
- **WHEN** the pager is swiped to the second page (and separately, when the Mengikuti tab is activated)
- **THEN** the selected tab and the visible page stay in sync (swiping selects Mengikuti; tapping Mengikuti scrolls the pager to its page)

#### Scenario: The bar names the owner of the lists

- **GIVEN** `loadProfile(userId)` answers a profile named "Sari Uji"
- **WHEN** the follow lists of that user are shown
- **THEN** the top bar's title is "Sari Uji"

#### Scenario: A failed name read leaves the lists alone

- **GIVEN** `loadProfile(userId)` answers `NetworkError` AND the followers read answers one row
- **WHEN** the screen is shown
- **THEN** the row is shown AND the bar has a back arrow and no title AND no message is shown

### Requirement: FollowList tabs honor the canonical list loading and refresh pattern

Each tab SHALL follow the canonical list loading/refresh contract (`mobile-design-system` / `docs/03-UX-Design.md` § "Canonical list loading and refresh pattern"): on **initial load** (no rows yet) a skeleton/placeholder with at most one in-content indicator and NO pull-to-refresh spinner; on **refresh** of existing content a `PullToRefreshBox` indicator over the **retained** row list (the scrollable stays mounted, the in-content initial-load indicator is NOT shown); the **empty / not-found / error** states are each drawn by the shared list-state kit (`mobile-design-system` § "List states share one centered look"), centered, inside a scrollable container (a single-item `LazyColumn`) so the pull-to-refresh gesture is recognized from them too, and a refresh from a non-content state does not flip back to the initial-load skeleton. The empty states SHALL show the "add person" icon in its circle and SHALL use distinct copy: an empty followers tab renders the "no followers yet" message and an empty following tab renders the "not following anyone yet" message (both `stringResource`).

#### Scenario: Initial load shows a skeleton, not the pull-to-refresh spinner

- **GIVEN** a tab in its initial load with no rows yet
- **THEN** a skeleton/placeholder with a single in-content indicator is shown AND the `PullToRefreshBox` spinner is NOT shown

#### Scenario: Refresh shows the spinner over retained rows

- **GIVEN** a tab already showing a loaded row list
- **WHEN** a pull-to-refresh is triggered
- **THEN** the `PullToRefreshBox` indicator shows over the retained rows (the list stays mounted) AND no second in-content initial-load indicator appears

#### Scenario: Distinct empty copy per tab

- **WHEN** the followers tab loads zero rows, and the following tab loads zero rows
- **THEN** the followers empty state renders the "no followers yet" copy AND the following empty state renders the "not following anyone yet" copy (each via `stringResource`)

#### Scenario: Refresh from a non-content state does not flip to the skeleton

- **GIVEN** a tab in its empty state (and separately, in its error state)
- **WHEN** a pull-to-refresh is triggered from that state
- **THEN** the state's scrollable container stays mounted and the initial-load skeleton is NOT shown (the refresh drives `isRefreshing`, never `isInitialLoad`), and the state is retained until the refresh resolves

### Requirement: Rows carry an inline optimistic follow/unfollow toggle

Every follower/following row whose user is NOT the calling viewer (`isSelf = false`) SHALL render an inline follow toggle at the row's trailing edge; a self row (`isSelf = true`) SHALL render no toggle. The toggle label is `profile_follow` ("Ikuti") when `followedByViewer = false` and `profile_unfollow` ("Mengikuti") when `true` — the SHIPPED profile-toggle copy (no new string key). It SHALL be the shared `PillButton` (`ui/components/PillButton.kt`): filled in `primary` for "Ikuti" and outlined for "Mengikuti", 36 dp high with a 48 dp minimum touch target. Activating the toggle SHALL NOT navigate (the rest of the row remains the `ProfileRoute` tap target).

The toggle SHALL reuse the shipped `mobile-profile` follow semantics through the `ProfileFlow` seam (`follow` → `POST /api/v1/follows/{id}`, `unfollow` → `DELETE`), with the outcome settled by ONE shared mapping (`FollowToggleOutcome.settle`) that `ProfileViewModel` also uses, so the two surfaces cannot drift:
- The action and its revert value come from the TAPPED row (the tab the user activated): a row showing "Ikuti" always issues `follow`, a row showing "Mengikuti" always `unfollow`, even if the other tab still holds a stale value for that user.
- Optimistic: on tap, `followedByViewer` flips immediately for EVERY loaded row of that user in BOTH tabs (the same user can appear in Pengikut and Mengikuti) and that user's toggles are disabled while the write is in flight; a second tap for the same user while in flight is a no-op.
- `Followed` / `Unfollowed` → the rows settle to `true` / `false`.
- `RateLimited` (429) → revert + the follow-churn message (`profile_follow_rate_limited`); `TargetGone` (the follow-`POST` constant 404) → revert + the neutral user-unavailable message (`profile_action_user_unavailable`); `NetworkError` → silent revert. Messages surface as a snackbar from a nullable UiState field cleared via `onMessageShown()` (no event bus).
- A list page load or refresh that lands while a toggle is in flight SHALL keep the in-flight optimistic value on that user's incoming rows (no flicker back).
- The write's network leg SHALL run under `withContext(NonCancellable)` with the in-flight claim taken before the launch (docs/11 § 2.2), so popping the screen mid-request does not abort a write the server may already have applied.
- The profile `followerCount` / `followingCount` are NOT mutated by the list (raw read snapshots; the parent `ProfileScreen` re-reads on resume).

#### Scenario: Non-self row shows the label matching followedByViewer

- **GIVEN** a loaded tab with row A (`followedByViewer = false`, `isSelf = false`) and row B (`followedByViewer = true`, `isSelf = false`)
- **WHEN** the rows render
- **THEN** row A shows "Ikuti" AND row B shows "Mengikuti"

#### Scenario: Self row exposes no toggle

- **GIVEN** a row with `isSelf = true`
- **WHEN** the row renders
- **THEN** it shows no follow toggle (only the identity and the row tap)

#### Scenario: Optimistic follow settles on success without navigating

- **GIVEN** row A showing "Ikuti" and a `ProfileFlow` whose `follow` returns `Followed`
- **WHEN** row A's toggle is activated
- **THEN** row A shows "Mengikuti" immediately AND `follow(A)` is called once AND no `ProfileRoute` navigation is emitted AND after the write resolves row A stays "Mengikuti" with its toggle re-enabled

#### Scenario: Unfollow from the own following list keeps the row

- **GIVEN** the viewer's own Mengikuti tab with row A (`followedByViewer = true`) and `unfollow` returning `Unfollowed`
- **WHEN** row A's toggle is activated
- **THEN** row A stays in the list AND shows "Ikuti"

#### Scenario: Failures revert, with the profile's messages

- **WHEN** a follow resolves `RateLimited`, then separately `TargetGone`, then separately `NetworkError`
- **THEN** each reverts the row to its pre-tap label AND the first surfaces the follow-churn message, the second the user-unavailable message, the third no message

#### Scenario: A user present in both tabs flips in both

- **GIVEN** user A appears in the loaded Pengikut AND Mengikuti tabs
- **WHEN** A's toggle is activated in either tab
- **THEN** A's row in both tabs reflects the optimistic value AND, after settle, the settled value

#### Scenario: The request matches the tapped row's label when the tabs disagree

- **GIVEN** user A shows "Ikuti" in the Pengikut tab (a stale value) AND "Mengikuti" in the Mengikuti tab
- **WHEN** A's toggle is activated in the Mengikuti tab
- **THEN** `unfollow(A)` is called (never `follow`) AND, on `Unfollowed`, A shows "Ikuti" in both tabs

#### Scenario: Duplicate tap while in flight is a no-op

- **GIVEN** a follow write for A is in flight
- **WHEN** A's toggle is activated again
- **THEN** no second `follow`/`unfollow` call is issued

#### Scenario: The write completes when the screen is popped mid-flight

- **GIVEN** a follow write for A is in flight
- **WHEN** the ViewModel is cleared (the entry is popped) before the write resolves
- **THEN** the `ProfileFlow.follow(A)` call still runs to completion (it is not cancelled)

### Requirement: The follow toggle shows its whole label at every text size

The shared follow toggle (the member rows, the profile header and the post-detail header) SHALL grow in height with the system text size, so that "Ikuti" and "Mengikuti" are never cut. At normal text size and below it SHALL be 36 dp high.

#### Scenario: The label is not cut at the largest text size

- **WHEN** the toggle is shown at the largest system text size
- **THEN** the height of the button is at least the height of its label

#### Scenario: The height at normal text size

- **WHEN** the toggle is shown at font scale 1.0
- **THEN** the button is 36 dp tall

### Requirement: All follow-list copy is sourced via shared resources

Every user-facing string on the follow-list surface (the two tab labels Pengikut / Mengikuti, the two empty-state messages, the loading / error / retry copy, the row handle format reuse, any count/section labels) SHALL be sourced via `:shared:resources` `stringResource(Res.string.<name>)` in single-language Bahasa Indonesia. The top bar's title is data (the owner's display name), not copy. No hardcoded UI string literal SHALL appear in the follow-list source. Each new key SHALL be covered by `SharedStringsCatalogTest`, which parses the declared keys from `strings.xml` and asserts they match the generated `Res.allStringResources` key set 1:1 (no per-change list or count edit).

#### Scenario: No hardcoded UI strings on the follow-list surface

- **WHEN** the `screens/followlist/` + `followlist/` sources are inspected
- **THEN** no hardcoded UI string literal appears AND every user-facing string resolves from a `Res.string` accessor AND `SharedStringsCatalogTest` passes (each new key is declared in `strings.xml` with a generated `Res.string` accessor)

### Requirement: Follow-list Koin wiring reuses the shared client

`FollowListApiClient` and `FollowListRepository` SHALL be registered as Koin singletons in `di/MobileModule.kt`, with `single<FollowListFlow> { get<FollowListRepository>() }`, reusing the shared `HttpClient` (no new client, no `X-Session-Id`). `FollowListViewModel` SHALL be obtained via androidx `viewModel { }` scoped to the Nav3 entry (resolving `FollowListFlow` and `ProfileFlow` through `koinInject`, the shipped screen pattern — `ProfileScreen` / the timeline screens) and SHALL talk only to those two repository seams — `FollowListFlow` for the list reads, the already-bound `ProfileFlow` (`ProfileRepository`) for the inline follow toggle, the return-from-profile re-read and the owner's name in the top bar — never to an ApiClient directly (the `UI → ViewModel → Repository → ApiClient` dependency direction). No second client or repository for the follow `POST`/`DELETE` SHALL be introduced.

#### Scenario: ViewModel depends on the repository seams, not the ApiClients

- **WHEN** inspecting `FollowListViewModel` and `di/MobileModule.kt`
- **THEN** `FollowListViewModel` depends on `FollowListFlow` (bound to `FollowListRepository`) and `ProfileFlow` (bound to `ProfileRepository`) and holds no `FollowListApiClient` / `ProfileApiClient` reference AND the repositories + clients are Koin singletons reusing the shared `HttpClient`
