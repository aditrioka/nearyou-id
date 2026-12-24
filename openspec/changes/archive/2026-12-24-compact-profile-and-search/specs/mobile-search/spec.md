## MODIFIED Requirements

### Requirement: SearchScreen renders the Cari surface and is navigation-free

The mobile app SHALL ship a composable `SearchScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/search/SearchScreen.kt`) that the app shell renders as the body of the **Cari** section. It SHALL be inset-free (`mobile-design-system` § "The app shell owns a single Scaffold and window insets"): no `Scaffold` and no back affordance. At its top it SHALL render only the search field, as the bar of the section, with a 1 dp line below it: (a) the shared single-line `SearchField`, a 40 dp pill inside a 48 dp touch target that grows with the text size (so it is not placed in a `NearYouTopBar`, whose height is fixed), with a hint via `stringResource(Res.string.search_hint)` ("Cari postingan"); (b) a clear affordance (visible while the field is non-empty) that empties the field and returns the screen to the Idle state — or, for a viewer known Free, to the Premium gate (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement). The field SHALL NOT take the focus by itself, so opening the section does not open the keyboard. Below the field, the screen SHALL render the username-suggestion block (per the § "Username suggestions render under the search field as the viewer types" requirement) above the result list / state surface, which fills the remaining space and maps to exactly one `SearchUiState` per the § "Screen state mapping" requirement.

The section SHALL return as it was left: the query and the results stay with the ViewModel, and the result list keeps its scroll position (`mobile-home-tab-host` § "A section returns as it was left"). A tap on the Cari item while the section is open SHALL scroll the result list to its top. A new search SHALL start at the top.

`SearchScreen` SHALL be navigation-free: it holds no back-stack reference; a result tap is resolved by the ViewModel and delivered to the hoisted `onOpenPost(...)` (per the § "A result tap opens PostDetailRoute hydrated from the by-id post read" requirement), and a suggestion tap invokes the hoisted `onOpenProfile(userId)`. No hardcoded UI string literals SHALL appear in the screen source (every `Text` / `contentDescription` resolves via `stringResource`). The screen SHALL render under `NearYouTheme` (light/dark).

#### Scenario: SearchScreen renders the search input and is navigation-free

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/search/SearchScreen.kt`
- **THEN** the screen renders a search text field (hint via `stringResource(Res.string.search_hint)`) and a clear affordance AND declares no `Scaffold` and no back affordance AND holds no back-stack reference (navigation is delivered via the hoisted `onOpenPost` / `onOpenProfile` / `onActivatePremium` lambdas only)

#### Scenario: No hardcoded UI strings in SearchScreen source

- **WHEN** inspecting `SearchScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

#### Scenario: The section returns with its query and position

- **GIVEN** the shell on Cari with results for "kopi", scrolled down
- **WHEN** the user opens Beranda and returns to Cari
- **THEN** the field still holds "kopi" AND the first visible result is the one it was left at AND no search was issued again

#### Scenario: A new search starts at the top

- **GIVEN** results for "kopi", scrolled down
- **WHEN** the user searches "sate"
- **THEN** the first result for "sate" is visible

#### Scenario: Opening the section does not open the keyboard

- **WHEN** the user opens the Cari section
- **THEN** the search field is not focused

#### Scenario: The search field is the top bar

- **WHEN** the Cari section is shown at font scale 1.0
- **THEN** the search field takes the first 48 dp of the section AND no title and no logo is shown

#### Scenario: The text in the search field is whole at the largest text size

- **WHEN** the Cari section is shown at font scale 2.0 and "kopi" is typed
- **THEN** the field is at least as high as its text

### Requirement: Screen state mapping covers idle, loading, results, empty, error, gate, rate-limit, and disabled states

`SearchScreen` state SHALL be modeled as a Compose-free `SearchUiState` (data class or sealed type) plus a pure projection `searchUiState(query: String, outcome: SearchOutcome?, isLoading: Boolean, isLoadingMore: Boolean, viewerKnownFree: Boolean, deletedPostIds: Set<String> = emptySet()): SearchUiState` — mirroring `mobile-global-timeline`'s `globalTimelineUiState(...)` — so the mapping is deterministically unit-testable in commonTest without composing the UI. `viewerKnownFree` is `true` only while the on-entry tier read has resolved the viewer as Free (per the § "The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403" requirement); it is `false` while the read is in flight, after a failed read, and for a Premium viewer. The projection MUST carry no PII (no `author_id`, no `rank`). The projection SHALL drop every hit whose `postId` is in `deletedPostIds` (the app-wide session-deleted set, `mobile-post-deletion`) without a re-query; a page emptied only by session deletions projects to **EmptyResults**. The screen SHALL render exactly one of these states, all copy via `stringResource`, following the `mobile-design-system` loading-state contract (never two simultaneous progress indicators). Every state without results SHALL be drawn by the shared list-state kit (`mobile-design-system` § "List states share one centered look"), centered in the space below the search bar and the suggestion block, with an icon where the kit or the list below names one:

- **Idle** (the post-trim query length is `< 2`, including the empty initial state, AND `viewerKnownFree = false`) → the search icon and a directive prompt via `stringResource(Res.string.search_idle_prompt)`; no request is issued and no result/error surface is shown. With `viewerKnownFree = true` the same below-2 query projects to **PremiumGate** instead (the on-entry upsell); still no request is issued.
- **Loading** (a first-page query in flight, no prior results) → grey post rows without a spinner or a visible text (`mobile-design-system` § "Canonical list loading and refresh pattern"), with `stringResource(Res.string.timeline_loading)` for screen readers; the load-more affordance is NOT shown.
- **Results** (`Results` with non-empty `hits`) → the list of result rows; a "Lihat lebih banyak" load-more control is shown when `nextOffset != null` (per the § "Pagination" requirement).
- **EmptyResults** (`Results` with empty `hits`) → the search icon and a node with `stringResource(Res.string.search_empty_results)` formatted with the current query (the `docs/03-UX-Design.md` § Search UX copy "Tidak ada postingan untuk '{query}'. Coba kata kunci lain."). The copy names **posts**, because a matching user can be shown above it. The title holds the whole query, also one with an abbreviation such as "Jl. Sudirman".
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
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.search_empty_results)` formatted with `qwerty` AND renders zero result rows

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

### Requirement: The search result card renders only API display fields and no PII

`SearchScreen` results (a search-specific row composable; the shipped search wire carries NO city, distance, or like/reply state) SHALL look like the flat post row of the feeds (`mobile-post-card`): a 40 dp avatar beside the name line and the text, 12 dp padding at the sides and a 1 dp line below, without a card surface or a gap between rows. They SHALL render only: the author **display identity** (the letter avatar + `authorDisplayName` + the Premium badge for a hit whose `author_is_premium` is `true` + the `@authorUsername` handle, reusing the `mobile-post-card` avatar/identity sub-treatments so they cannot drift), the post `content`, and the `created_at` time label (the compact relative age per `mobile-design-system` § "Post and notification times render as relative ages", through the same shared `PostIdentityText` as the feed row). The row SHALL render NO engagement action row (no like/reply affordance — the wire returns no such state), NO city label, and NO distance. The `author_id` (a UUID) and the `rank` score MUST NOT be rendered in any UI node. Tokens, the `author_id`, the `rank`, and response bodies MUST NOT be logged: the shipped `HttpClientFactory` `LogLevel.HEADERS` already excludes response bodies, and this capability MUST NOT widen logging. The user-typed `q=<query>` travels in the request line, which `LogLevel.HEADERS` logs in debug builds, so the shared client masks its value there (`mobile-chat` § "The conversation list searches by person").

#### Scenario: author_id and rank are not in the rendered tree while display identity is

- **GIVEN** a search hit with `author_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "dewi.kuliner"`, `authorDisplayName = "Dewi Lestari"`, `rank = 0.83`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains NO node whose text contains `"11111111-1111-1111-1111-111111111111"` AND NO node whose text contains `"0.83"` AND contains the "Dewi Lestari" display-name node and the "@dewi.kuliner" handle node AND renders no like/reply action row and no city/distance

#### Scenario: Only a Premium author's result shows the badge

- **GIVEN** a search response with one hit carrying `"author_is_premium": true` and one carrying `false`
- **WHEN** the results render
- **THEN** exactly one result shows a node with the content description "Akun Premium", the first hit's

#### Scenario: Result rows touch each other

- **WHEN** two results render
- **THEN** the top of the second row is the bottom of the first AND each is one tap target

### Requirement: The Premium gate renders the Free-tier upsell panel on entry for a known-Free viewer and reactively on 403

While the search surface state is `PremiumGate` — either the reactive `403 premium_required` outcome, or the on-entry gate for a known-Free viewer described below — `SearchScreen` SHALL render a Free-tier upsell panel, drawn by the shared list-state kit and centered in the space below the search bar, which stays visible:

- the Premium star icon in its circle
- an explanatory body via `stringResource` (e.g. `search_premium_gate_body`) describing that search is a Premium feature
- a primary CTA via `stringResource(Res.string.cta_activate_premium)` ("Aktifkan Premium", the shared key; there is no search-specific CTA key)

The CTA SHALL invoke a hoisted `onActivatePremium` callback that the host (the `appEntryProvider` call site) wires to push `PaywallRoute(entry = PaywallEntry.SEARCH_GATE)` onto the root back stack (the `mobile-paywall` capability — mockup frame 17, `docs/03-UX-Design.md` § Paywall & Premium Disclosure). `SearchScreen` SHALL remain navigation-free: it holds no back-stack reference, and navigation is delivered only via the hoisted callback.

**On-entry gate (`docs/03-UX-Design.md` § Search UX — "Free users see an upsell on tap").** Each time the Cari section opens, or comes back from under a pushed screen, the `HomeRoute`-scoped `SearchViewModel` SHALL resolve the viewer's tier, unless the viewer is already known Premium, with the established self-profile read — `SelfUserIdProvider.selfUserId()` then `ProfileFlow.loadProfile(selfId)` — the same seam `UsernameCustomizationViewModel` / `NearbyTimelineViewModel` use. The effective tier is the read's `isPremium` OR `purchaseConfirmed.value` (the `mobile-premium-entitlement` signal), so a buyer whose read lags the webhook is never gated. While a repeated read is in flight, or when it fails, the earlier answer SHALL stay. The resolution SHALL drive the projection's `viewerKnownFree` input:

- read `Loaded` with `isPremium = false` and no confirmed purchase → known Free: the below-2-query surface (the would-be Idle prompt) renders the upsell panel before anything is typed, and no search request is issued for it;
- read `Loaded` with `isPremium = true`, OR a confirmed purchase → known Premium: the Idle prompt;
- no answer yet (the first read in flight), a missing self id, or any non-`Loaded` read outcome → NOT known Free: the Idle prompt (optimistic degradation — never an error wall; the reactive `403` backstops correctness).

The on-entry gate is a UX pre-check, NOT an enforcement point; the server's `403` stays authoritative. The search field SHALL remain usable while the on-entry gate shows, and an eligible query SHALL still be issued through the normal debounce/submit path, so the server decides (the profile `isPremium` is `premium_active` only, while the search gate also admits `premium_billing_retry`; a `403` consumes no search quota because the gate precedes the rate limiter). A first-page answer that proves Premium-tier access — `Results` or `RateLimited` — SHALL mark the viewer known Premium for the rest of the session (clearing the field afterwards returns to the Idle prompt, not the upsell). Known Premium is **sticky**: whichever of the self read, a Premium-proving answer, or a confirmed purchase lands first, a later self read SHALL NOT downgrade it back to Free (tier writes move only toward Premium). A `403` SHALL NOT mark the viewer known Free (the reactive gate already renders for that query, and during the webhook-lag window the activating notice below owns the panel).

During the post-purchase webhook-lag window (`mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window") the gate panel SHALL render `premium_activating_body` in place of the upsell body, and its button SHALL become "Coba lagi" (`cta_retry`). The button re-runs the current query through the screen's existing retry path instead of opening the paywall. That is the state the once-only re-run below lands in when it returns `PremiumGate` again. `SearchScreen` reads the signal through the shared fail-safe resolver. The on-entry gate is never shown while `purchaseConfirmed` is `true` (the effective tier is known Premium), so only the reactive gate can carry the activating notice.

The gate panel SHALL NOT issue a search request on its own while shown (requests come only from the viewer editing or submitting the query), with one exception: when the viewer becomes known Premium while the outcome is `PremiumGate`, through the `purchaseConfirmed` signal or through the self read of a repeated opening, the `SearchViewModel` SHALL re-run the current query exactly once, as if retried. The same `purchaseConfirmed` transition SHALL also mark the viewer known Premium, lifting an on-entry gate to the Idle prompt with no request issued. The server `403` remains authoritative; during the post-purchase webhook-lag window the re-run MAY return `PremiumGate` again.

This resolves the v1 informational-placeholder state: the CTA is no longer a no-op. GitHub issue [#254](https://github.com/aditrioka/nearyou-id/issues/254) is addressed by the change introducing this behavior, and the on-entry gate resolves GitHub issue [#253](https://github.com/aditrioka/nearyou-id/issues/253). The `429` rate-limit state is unaffected: it is a Premium-tier limit, so a user who reaches it is already Premium and is shown a countdown/retry, never a paywall CTA.

#### Scenario: 403 renders the upsell panel with the Premium CTA

- **GIVEN** a `FakeSearchFlow` returning `SearchOutcome.PremiumGate` for a valid query
- **WHEN** `SearchScreen` renders
- **THEN** the rendered tree contains the upsell body (`search_premium_gate_body`) AND a CTA labelled `stringResource(Res.string.cta_activate_premium)`

#### Scenario: The upsell CTA pushes PaywallRoute with the search-gate entry-context

- **GIVEN** the upsell panel composed over a test root back stack (or the `appEntryProvider` call site over a test root back stack)
- **WHEN** the "Aktifkan Premium" CTA is activated
- **THEN** a `PaywallRoute(entry = PaywallEntry.SEARCH_GATE)` is appended to the root back stack AND `SearchScreen` holds no back-stack reference (navigation is delivered via the hoisted `onActivatePremium` callback)

#### Scenario: A known-Free viewer sees the upsell before typing

- **GIVEN** `SearchScreen` whose self-profile read returns `Loaded(isPremium = false)` AND no confirmed purchase
- **WHEN** the screen first renders with an empty query
- **THEN** the rendered tree contains `search_premium_gate_body` AND the "Aktifkan Premium" CTA AND does NOT contain the Idle prompt (`search_idle_prompt`) AND no search request has been issued

#### Scenario: A Premium viewer opens to the Idle prompt

- **GIVEN** `SearchScreen` whose self-profile read returns `Loaded(isPremium = true)`
- **WHEN** the screen first renders with an empty query
- **THEN** the rendered tree contains the Idle prompt AND does NOT contain `search_premium_gate_body`

#### Scenario: A viewer who became Premium elsewhere is noticed on return

- **GIVEN** the Cari section left while it showed the upsell to a known-Free viewer AND no confirmed purchase on this device
- **WHEN** the self-profile read now returns `Loaded(isPremium = true)` and the viewer opens the section again
- **THEN** the Idle prompt replaces the upsell AND no search request is issued

#### Scenario: A gated query is answered once the viewer is Premium

- **GIVEN** the Cari section left while the query "kopi" showed the upsell after a `403`
- **WHEN** the self-profile read now returns `Loaded(isPremium = true)` and the viewer opens the section again
- **THEN** "kopi" is searched exactly once more AND its results replace the upsell

#### Scenario: A repeated read that fails keeps the gate

- **GIVEN** a viewer resolved known Free
- **WHEN** the section opens again and the self read fails
- **THEN** the upsell panel stays

#### Scenario: A pending, failed, or missing self read degrades to the Idle prompt

- **GIVEN** a `SearchViewModel` whose self read is still in flight, OR returns a non-`Loaded` outcome (e.g. `NetworkError`), OR whose `SelfUserIdProvider` returns null
- **WHEN** its `uiState` is observed with an empty query
- **THEN** the surface is `Idle` (never `PremiumGate`, never an error state)

#### Scenario: A known-Free viewer's query is still decided by the server

- **GIVEN** a `SearchViewModel` resolved known Free on entry
- **WHEN** the viewer submits `"kopi"` and the flow returns `Results`, and the viewer then clears the field
- **THEN** a search for `"kopi"` was issued AND the surface showed `Results` AND after clearing the surface is `Idle` (the server answer marked the viewer known Premium), not `PremiumGate`

#### Scenario: A known-Free viewer's rate-limited answer also proves Premium

- **GIVEN** a `SearchViewModel` resolved known Free on entry
- **WHEN** the viewer submits `"kopi"` and the flow returns `RateLimited(60)`, and the viewer then clears the field
- **THEN** after clearing the surface is `Idle`, not `PremiumGate` (a `429` is a Premium-tier limit)

#### Scenario: A late Free read never downgrades a Premium-proving answer

- **GIVEN** a `SearchViewModel` whose self read is still in flight
- **WHEN** the viewer submits `"kopi"` and the flow returns `Results`, then the self read lands `Loaded(isPremium = false)`, then the viewer clears the field
- **THEN** the surface is `Idle` after clearing, never `PremiumGate`

#### Scenario: A purchase confirmed while the read is in flight is not overwritten

- **GIVEN** a `SearchViewModel` whose self read is still in flight
- **WHEN** `purchaseConfirmed` becomes `true` and the read then lands `Loaded(isPremium = false)`
- **THEN** the surface stays `Idle`, never `PremiumGate`

#### Scenario: A known-Free viewer's 403 keeps the gate

- **GIVEN** a `SearchViewModel` resolved known Free on entry
- **WHEN** the viewer submits `"kopi"` and the flow returns `PremiumGate`, and the viewer then clears the field
- **THEN** the surface is `PremiumGate` after the query AND still `PremiumGate` after clearing (the on-entry gate stands)

#### Scenario: A confirmed purchase lifts the on-entry gate without a request

- **GIVEN** a `SearchViewModel` resolved known Free on entry with an empty query
- **WHEN** `purchaseConfirmed` becomes `true`
- **THEN** the surface becomes `Idle` AND no search request is issued

#### Scenario: A purchase confirmed before entry is never gated on entry

- **GIVEN** `purchaseConfirmed` is already `true` AND the self read returns `Loaded(isPremium = false)` (the webhook has not landed)
- **WHEN** a `SearchViewModel` is created and its read resolves
- **THEN** the surface is `Idle`, never `PremiumGate`

#### Scenario: The on-entry gate renders on Kotlin/Native

- **GIVEN** the iOS flow test (`SearchFlowIosTest`) binding a self-profile read with `isPremium = false`
- **WHEN** `SearchScreen` first renders on the iOS simulator target
- **THEN** the upsell body renders AND the Idle prompt does not

#### Scenario: A confirmed purchase re-runs the gated query once

- **GIVEN** `SearchViewModel` whose outcome for query `"kopi"` is `PremiumGate` AND a `purchaseConfirmed` flow that is `false`
- **WHEN** `purchaseConfirmed` becomes `true` AND the flow now returns `Results` for `"kopi"`
- **THEN** exactly one additional search for `"kopi"` is issued AND the outcome becomes `Results`

#### Scenario: A confirmed purchase does not re-query outside the gate

- **GIVEN** `SearchViewModel` whose outcome is `Results` (not `PremiumGate`)
- **WHEN** `purchaseConfirmed` becomes `true`
- **THEN** no additional search request is issued

#### Scenario: The gate shows the activating notice and a retry after a confirmed purchase

- **GIVEN** `SearchScreen` whose Koin graph binds a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run AND a `FakeSearchFlow` returning `SearchOutcome.PremiumGate`
- **WHEN** the screen renders the gate for a valid query and its "Coba lagi" control is activated
- **THEN** the rendered tree contains `premium_activating_body` AND does NOT contain `search_premium_gate_body` AND contains no "Aktifkan Premium" control AND the same query is searched once more AND the hoisted `onActivatePremium` is never invoked

### Requirement: Username suggestions render under the search field as the viewer types

The Cari surface SHALL implement the `docs/03-UX-Design.md` § Search UX username autocomplete over the `premium-search` username-suggestion endpoint (`GET /api/v1/search/usernames?q=<prefix>`), closing issue [#252](https://github.com/aditrioka/nearyou-id/issues/252). While the query yields a username prefix (per the § "A client-side username-prefix guard decides when suggestions are fetched" requirement), the viewer is not known Free and the post search is not showing RateLimited, `SearchViewModel` SHALL fetch suggestions 300 ms after the last keystroke, independently of the 500 ms post search. `SearchScreen` SHALL render up to 5 suggestion rows in a block above the post-result surface, under a label `stringResource(Res.string.search_suggestions_header)` ("Pengguna"). The line below its last row separates it from the results. Each row SHALL be the shared `UserRow` (letter avatar, display name + Premium badge when `is_premium`, `@username` via `post_card_handle`), with the whole row as the tap target and the `user_id` used only as the navigation key (never rendered). A row tap SHALL invoke the hoisted `onOpenProfile(userId)`, which the `appEntryProvider` call site wires to push `ProfileRoute(userId)` onto the root back stack. The block SHALL be visible only while the surface is Loading, Results, EmptyResults or Error (hidden on Idle, PremiumGate, RateLimited, Disabled and SessionRedirect). The block SHALL take at most half of the content height below the top bar; rows that need more scroll inside the block, so the result surface (and its retry or upsell control) always keeps at least half.

#### Scenario: Typing a username prefix shows suggestion rows

- **GIVEN** `SearchScreen` over a `FakeSearchFlow` whose `suggestUsernames` returns two users
- **WHEN** a Premium viewer types `adi`
- **THEN** after the 300 ms debounce `suggestUsernames("adi")` is called once AND the "Pengguna" block renders two rows with each display name and `@username` AND no row text contains a user id

#### Scenario: A suggestion tap opens the profile

- **WHEN** the viewer taps a suggestion row
- **THEN** `onOpenProfile` is invoked with that row's `user_id`

#### Scenario: The block hides behind blocking states

- **WHEN** the suggestion list is non-empty AND the surface is PremiumGate, RateLimited, Disabled or SessionRedirect
- **THEN** no suggestion block renders

#### Scenario: A tall block leaves the result surface reachable

- **GIVEN** five suggestion rows whose natural height exceeds half of the content area
- **WHEN** the post search fails with a network error
- **THEN** the suggestion block is at most half the content height AND the retry control renders

#### Scenario: Suggestions render beside an empty post result

- **WHEN** the post search returns no results AND suggestions returned one user
- **THEN** the empty-results message and the one suggestion row both render
