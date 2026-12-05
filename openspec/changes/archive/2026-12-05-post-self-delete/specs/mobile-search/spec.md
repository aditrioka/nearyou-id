## MODIFIED Requirements

### Requirement: Screen state mapping covers idle, loading, results, empty, error, gate, rate-limit, and disabled states

`SearchScreen` state SHALL be modeled as a Compose-free `SearchUiState` (data class or sealed type) plus a pure projection `searchUiState(query: String, outcome: SearchOutcome?, isLoading: Boolean, isLoadingMore: Boolean, viewerKnownFree: Boolean, deletedPostIds: Set<String> = emptySet()): SearchUiState` — mirroring `mobile-global-timeline`'s `globalTimelineUiState(...)` — so the mapping is deterministically unit-testable in commonTest without composing the UI. `viewerKnownFree` is `true` only while the on-entry tier read has resolved the viewer as Free (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement); it is `false` while the read is in flight, after a failed read, and for a Premium viewer. The projection MUST carry no PII (no `author_id`, no `rank`). The projection SHALL drop every hit whose `postId` is in `deletedPostIds` (the app-wide session-deleted set, `mobile-post-deletion`) without a re-query; a page emptied only by session deletions projects to **EmptyResults**. The screen SHALL render exactly one of these states, all copy via `stringResource`, following the `mobile-design-system` loading-state contract (never two simultaneous progress indicators):

- **Idle** (the post-trim query length is `< 2`, including the empty initial state, AND `viewerKnownFree = false`) → a directive prompt via `stringResource(Res.string.search_idle_prompt)`; no request is issued and no result/error surface is shown. With `viewerKnownFree = true` the same below-2 query projects to **PremiumGate** instead (the on-entry upsell); still no request is issued.
- **Loading** (a first-page query in flight, no prior results) → a single loading indicator via `stringResource(Res.string.timeline_loading)`; the load-more affordance is NOT shown.
- **Results** (`Results` with non-empty `hits`) → the search-result-card list; a "Lihat lebih banyak" load-more control is shown when `nextOffset != null` (per the § "Pagination" requirement).
- **EmptyResults** (`Results` with empty `hits`) → a node with `stringResource(Res.string.search_empty_results)` formatted with the current query (the `docs/03-UX-Design.md:244` copy "Tidak ada hasil untuk '{query}'. Coba kata kunci lain.").
- **Error** (`NetworkError` or retryable `Error`) → a node with `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)` that re-issues the current query.
- **PremiumGate** (`PremiumGate`, or a below-2 query with `viewerKnownFree = true`) → the Free-tier upsell panel (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement).
- **RateLimited** (`RateLimited`) → the rate-limit modal (per the § "Rate-limit modal" requirement).
- **Disabled** (`Disabled`) → a node with `stringResource(Res.string.search_disabled)` (the kill-switch state; no retry control, since retrying cannot help while the flag is off).
- **SessionExpired** (`SessionExpired`) → a neutral redirect placeholder via `stringResource` (e.g. `timeline_session_redirect`) with NO retry control and NOT the connectivity copy (the in-screen complement to the reliable `SignInScreen` re-route).

An eligible query (post-trim length `2..100`) projects from its outcome exactly as above regardless of `viewerKnownFree` — the server's answer governs once a query is issued.

#### Scenario: Projection maps each outcome to its state deterministically

- **WHEN** the projection is invoked (with `viewerKnownFree = false`) for a `< 2`-char query (Idle), an in-flight first-page query (Loading), `Results(non-empty, nextOffset != null)`, `Results(non-empty, nextOffset = null)`, `Results(empty)`, `PremiumGate`, `RateLimited(...)`, `Disabled`, `NetworkError`, and `SessionExpired`
- **THEN** it returns Idle / Loading / Results(with load-more) / Results(without load-more) / EmptyResults / PremiumGate / RateLimited / Disabled / Error / SessionExpired respectively, deterministically (no wall-clock or platform dependency)

#### Scenario: A known-Free viewer's below-2 query projects to the gate, an eligible one to its outcome

- **WHEN** the projection is invoked with `viewerKnownFree = true` for the empty query, for `"a"`, and for `"jakarta"` with a `Results(non-empty, nextOffset = null)` outcome
- **THEN** the empty and `"a"` queries return PremiumGate AND `"jakarta"` returns Results (the server answer governs an issued query)

#### Scenario: EmptyResults renders the query-formatted copy

- **WHEN** the outcome is `Results` with empty `hits` and the query is `qwerty`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.search_empty_results)` formatted with `qwerty` AND renders zero result cards

#### Scenario: Error shows network copy and a retry control

- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_error_network)` AND a clickable node whose text matches `stringResource(Res.string.cta_retry)`

#### Scenario: Disabled renders the kill-switch copy with no retry and not the connectivity error

- **WHEN** the outcome is `Disabled`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.search_disabled)` AND renders no retry control AND does NOT contain `stringResource(Res.string.signin_error_network)` (the kill-switch state is distinct from the connectivity error)

#### Scenario: SessionExpired renders the neutral redirect, not the connectivity error

- **WHEN** the outcome is `SessionExpired`
- **THEN** the rendered tree contains the neutral redirect notice (`stringResource(Res.string.timeline_session_redirect)`) AND does NOT contain `stringResource(Res.string.signin_error_network)` AND does NOT contain a `stringResource(Res.string.cta_retry)` control (the connectivity-error state is reserved for `NetworkError` / `Error`)

#### Scenario: Session-deleted hits are filtered without a re-query

- **GIVEN** a `SearchViewModel` showing results that include post `D`
- **WHEN** `D` enters the shared `deletedPostIds` set, and separately when the page's only hit is `D`
- **THEN** `D` leaves the results with no second `SearchFlow.search` call AND the emptied page projects to `EmptyResults` — backed by `SearchViewModelTest.aSessionDeletedPost_isFilteredFromTheResults_withoutAReQuery` and `aResultsPageEmptiedByDeletion_projectsEmptyResults`

### Requirement: SearchApiClient and SearchRepository are Koin singletons behind a testable seam

`SearchApiClient` and `SearchRepository` SHALL be registered in the commonMain Koin `mobileModule`. `SearchRepository` SHALL be bound behind a `SearchFlow` interface (`single<SearchFlow> { get<SearchRepository>() }`) so a `FakeSearchFlow` can drive the screen + ViewModel tests, mirroring the timeline seams. `SearchFlow` SHALL declare both `search(query, offset)` and `resolvePostTarget(postId): PostTargetResolution`; `SearchRepository` SHALL implement `resolvePostTarget` over the shared `SinglePostApiClient` Koin singleton's `fetchFullPost` through the shared `SinglePostFullResult` → `PostTargetResolution` mapping (the one `NotificationsRepository` also uses), logging only a type tag on `Unavailable` (never the post id, body, or any PII).

The `SearchViewModel` SHALL be scoped to the `SearchRoute` NavEntry (resolved via `viewModel { … }` under the root `NavDisplay`'s `rememberViewModelStoreNavEntryDecorator()` for `SearchRoute`, the pushed-route precedent). It takes the `SearchFlow`, the `ProfileFlow` + `SelfUserIdProvider` self-read seam, the fail-safe `purchaseConfirmed` signal, and the shared `PostDeleteRepository.deletedPostIds` set (a required parameter with no default, so the screen cannot silently drop the wiring). It folds that set into its own held state through a collector rather than `combine`, so a result tap's consumed-once detail target and the filtered results come from one `state.map` pipeline. It holds the query, the in-flight flags, the retained outcome, the retained `nextOffset`, the resolved tier, the resolving card id, the consumed-once pending detail target, and the session-deleted set, and it issues the search via the `SearchFlow` seam (debounced + on submit). It SHALL expose ONE `uiState: StateFlow<SearchScreenUiState>` via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)` (docs/11 §2.2) whose surface is the pure `searchUiState(...)` projection; the raw `outcome` MAY stay exposed as the white-box test seam (the `GlobalTimelineViewModel` precedent). The query/results state is owned by the ViewModel, NOT composition-scoped `remember`.

#### Scenario: Koin registers the search graph behind the flow interface

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt`
- **THEN** `mobileModule` declares singletons for `SearchApiClient` and `SearchRepository` (the latter over `SearchApiClient` + the shared `SinglePostApiClient`) AND binds `single<SearchFlow> { get<SearchRepository>() }`

#### Scenario: SearchViewModel issues the query through the SearchFlow seam

- **GIVEN** a commonTest `SearchViewModel` over a `FakeSearchFlow`
- **WHEN** a valid query is submitted and, separately, a load-more is requested
- **THEN** the ViewModel invokes `SearchFlow.search(query, offset = 0)` for the query and `SearchFlow.search(query, offset = <nextOffset>)` for the load-more, exposing the resulting outcome + retained `nextOffset`

#### Scenario: resolvePostTarget maps the full by-id read

- **GIVEN** a MockEngine-backed `SearchRepository` whose `GET /api/v1/posts/p1` returns `200` with the shipped mixed-case full projection (bare `id`/`authorUsername`/`authorDisplayName`/`content`/`createdAt`/`imageUrl`, snake `city_name`/`liked_by_viewer`/`reply_count`), and separately returns `404 post_not_found`
- **WHEN** `resolvePostTarget("p1")` runs for each
- **THEN** the `200` yields `PostTargetResolution.Resolved` carrying those values AND the `404` yields `PostTargetResolution.Unavailable`

#### Scenario: The ViewModel exposes one screen state

- **WHEN** inspecting `SearchViewModel`
- **THEN** the screen collects a single `uiState: StateFlow<SearchScreenUiState>` (query + surface + resolving card id + pending nav target) AND `isLoading` / `isLoadingMore` / the resolved tier are not public flows
