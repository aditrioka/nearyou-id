# mobile-notifications-list Specification

## Purpose
The mobile in-app notifications surface — the Notifikasi bottom-nav section's `NotificationsScreen` and its supporting seam (`NotificationsApiClient` / `NotificationsRepository` behind a `NotificationsFlow` interface / a shell-`NavEntry`-scoped `NotificationsViewModel` / a Compose-free `NotificationsUiState` projection) over the **shipped** `/api/v1/notifications` read API. It renders the authenticated caller's notification feed (loading / content / empty / error states; type-keyed Bahasa Indonesia copy that names the actor in bold — display name, else username, from the list's read-time `actor_display_name` / `actor_username` — falling back to generic-actor copy for system or masked actors, + `body_data` excerpts; the `actor_user_id` / `target_id` UUID is never rendered or logged), with optimistic mark-read / mark-all-read (per-id revert on transport failure) and pull-to-refresh, parsing the SHIPPED mixed-case wire (opaque base64url `next_cursor`, non-null `body_data`, `{count}`, `{marked_read}`, `204`/`404 not_found`) — guarded by a negative-regression test against the superseded keys `unread_count` and `marked`. Cursor load-more (infinite scroll) is wired (the list appends pages on scroll-to-end via the shared `LoadMoreController`). Tapping a row also deep-links to its target (post detail, profile, or chat thread, resolved from the row's `(type, target_type, target_id, actor)`): a reply target opens its parent post focused on the reply via `GET /api/v1/replies/{reply_id}/post`, and an actor-less `chat_message_redacted` opens its thread with the partner read from `GET /api/v1/conversations/{conversation_id}`; a failed by-id read shows a transient "tidak tersedia" affordance instead of navigating ([#379](https://github.com/aditrioka/nearyou-id/issues/379)). Actor-name rendering shipped with `notification-actor-identity` ([#194](https://github.com/aditrioka/nearyou-id/issues/194)). The list renders mockup frame 4 since `mobile-notifications-grouping-and-freshness` (STG-4): unread rows are grouped under a **Baru** header and read rows under **Sebelumnya**; since `flat-chat-and-notifications` the rows are flat with a thin line under each, a per-type icon without a container, the avatar of the person the copy names, a time label and an unread tint without a dot. Since `mobile-relative-age-timestamps` (STG-46) that label is the compact relative age from `relativeAgeLabel` ("5 mnt" / "2 j" / "Kemarin"), not a clock time. A pull-to-refresh prepend stays in view through the shared `PinToTopOnPrepend` helper (`mobile-design-system`). The unread badge stays the shell's concern (`mobile-home-tab-host`): it is re-read on push arrival and resume since `mobile-notifications-live-unread-badge` ([#197](https://github.com/aditrioka/nearyou-id/issues/197)). The shell forwards that count to the list, which reloads every loaded row when the count changed and exceeds the unread rows it holds, so a lit badge never opens onto a stale list (STG-45) and a user further down keeps their place (`keep-section-position`, STG-74).
## Requirements
### Requirement: NotificationsScreen renders the in-app notifications surface

The mobile app SHALL ship a composable `NotificationsScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/notifications/NotificationsScreen.kt`) that renders the authenticated caller's notification feed. The screen is **navigation-free** — it holds no back-stack reference and is embedded by the shell as the Notifikasi section's content (mirroring how `GlobalTimelineScreen` is embedded by the Home tab host); it therefore has NO back affordance (the user leaves via the bottom-nav sections). The screen SHALL display: (a) a top-bar title via `stringResource(Res.string.notifications_title)` ("*Notifikasi*"); (b) a scrollable list of notification rows (per the § "Notification row renders type-keyed copy" requirement) wrapped in a pull-to-refresh container; (c) the loading / content / empty / error states per the § "Screen state mapping" requirement; (d) a "mark all read" action per the § "Mark-all-read action" requirement. No hardcoded UI string literals SHALL appear in the screen source. The screen SHALL render under `NearYouTheme` (light/dark).

#### Scenario: Initial render shows the notifications title

- **WHEN** a test composes `NotificationsScreen` under `NearYouTheme` with a `FakeNotificationsFlow` emitting a loaded list
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.notifications_title)`

#### Scenario: No hardcoded UI strings in NotificationsScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/notifications/NotificationsScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / label call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

### Requirement: Notifications fetch targets the canonical endpoint with Bearer auth and an opaque cursor

`NotificationsApiClient` SHALL issue `GET /api/v1/notifications` (the canonical endpoint; the path source of truth is the SHIPPED `backend/ktor/src/main/kotlin/id/nearyou/app/notifications/NotificationRoutes.kt`). The first-page request SHALL omit the `cursor` parameter and MAY set `limit`. When a subsequent page is requested, the `cursor` query parameter SHALL be the **opaque `next_cursor` token** returned by the prior response, passed back **verbatim** (the client MUST NOT parse, reformat, or treat it as a timestamp). The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin (this capability MUST NOT reimplement token attachment). The list `unread` filter, when used, SHALL be the query parameter `unread=true` (NOT `unread_only`).

#### Scenario: First-page request shape

- **GIVEN** a Ktor MockEngine capturing outbound requests
- **WHEN** `NotificationsApiClient.fetch(...)` runs for the first page
- **THEN** the captured request is `GET` with path `/api/v1/notifications` AND carries NO `cursor` query parameter

#### Scenario: Opaque cursor is passed back verbatim

- **GIVEN** a prior response returned `next_cursor = "eyJjIjoi..."` (an opaque base64url token)
- **WHEN** the client requests the next page with that cursor
- **THEN** the captured request carries `cursor=eyJjIjoi...` byte-for-byte (no decoding, no reformatting, no timestamp parsing)

### Requirement: Response DTOs mirror the SHIPPED notifications wire

`NotificationsApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/notifications/NotificationRoutes.kt` (`NotificationListResponse` / `NotificationDto`) — which is **mixed-case, NOT uniformly snake_case**; the `in-app-notifications` spec describes the same wire. The mobile DTOs MUST follow that shipped source. Specifically:
- `NotificationDto`: bare (camelCase, no `@SerialName`) `id` (String), `type` (String); `@SerialName` snake_case `actor_user_id` (String?, nullable), `actor_username` (String?, nullable, default null), `actor_display_name` (String?, nullable, default null), `target_type` (String?, nullable), `target_id` (String?, nullable), `body_data` (a non-null JSON object — the backend defaults absent/invalid to `{}`; the DTO field is non-nullable), `created_at` (String), `read_at` (String?, nullable).
- `NotificationListResponse`: `items: List<NotificationDto>`, `@SerialName("next_cursor") nextCursor: String? = null` where `next_cursor` is an **opaque base64url token** (NOT an ISO timestamp).
- The unread-count response DTO SHALL parse `{ "count": <Long> }` (NOT `unread_count`); the read-all response DTO SHALL parse `{ "marked_read": <Int> }` (NOT `marked`).

The shared `Json` (`ignoreUnknownKeys = true`, `explicitNulls = false`) SHALL be reused; `next_cursor` and the nullable fields MUST tolerate absence.

#### Scenario: Full notification shape parses against the shipped mixed-case wire

- **GIVEN** a MockEngine returning a 200 body whose item uses the SHIPPED wire keys (`id`, `type` bare; `actor_user_id`, `target_type`, `target_id`, `body_data`, `created_at`, `read_at` snake) plus top-level `next_cursor`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed item exposes `type`, `actorUserId`, `bodyData`, `createdAt`, and `readAt` AND `nextCursor` is present

#### Scenario: Other field names do NOT populate — regression guard

- **GIVEN** a MockEngine returning an unread-count body `{ "unread_count": 3 }` and a read-all body `{ "marked": 5 }` (names an earlier version of the spec used, NOT the shipped wire)
- **THEN** the parsed unread-count DTO's `count` is absent/default (the `unread_count` key does not populate it) AND the parsed read-all DTO's `marked_read` is absent/default — a fixture MUST use the shipped keys (`count`, `marked_read`) so this regression cannot slip in

#### Scenario: body_data is non-null and absent next_cursor tolerated

- **GIVEN** a MockEngine returning an item with `body_data` present as `{}` and a top-level body with no `next_cursor`
- **THEN** parsing succeeds AND `bodyData` is a non-null empty JSON object AND `nextCursor` is null

#### Scenario: Actor identity fields parse when present and default to null when absent

- **GIVEN** a MockEngine returning one item with `actor_username = "bob_x"` and `actor_display_name = "Bob Builder"` and a second item with neither key (the masked / system case)
- **WHEN** the response is parsed
- **THEN** the first item exposes `actorUsername = "bob_x"` and `actorDisplayName = "Bob Builder"` AND the second item's `actorUsername` and `actorDisplayName` are null AND parsing does not fail

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`NotificationsRepository` SHALL map each fetch result to exactly one member of a sealed `NotificationsOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`), with no generic "load failed" fallthrough:
- **HTTP 200** → `Loaded(items, nextCursor)`.
- **HTTP 401** → handled upstream by the shipped Ktor `Auth` `refreshTokens` (terminal 401 → `SessionInvalidator` clears the store + re-routes to `SignInScreen`). The repository MUST NOT reimplement 401 refresh/retry.
- **HTTP 400** (`invalid_cursor` — not expected on the always-valid first page) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash). The diagnostic MUST carry only the HTTP status / outcome type — NEVER `actor_user_id`, `target_id`, `body_data`, the response body, or any token.
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable).

#### Scenario: 200 maps to Loaded carrying items and cursor

- **GIVEN** a MockEngine returning 200 with 3 items and top-level `next_cursor = "tok"`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with 3 items AND `nextCursor = "tok"`

#### Scenario: 5xx / network-IO maps to NetworkError

- **GIVEN** a MockEngine returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs

#### Scenario: Error diagnostics carry no PII or body

- **WHEN** the repository emits a diagnostic for an HTTP 400 (or any non-200) outcome
- **THEN** the logged diagnostic contains only the HTTP status and/or the `NotificationsOutcome` type AND contains NO `actor_user_id` / `target_id` / `body_data` / raw response body / token (mirroring the shipped `GlobalTimelineRepository` log discipline)

#### Scenario: Every fetch result maps to exactly one outcome

- **WHEN** inspecting the repository result mapping and the `NotificationsOutcome` sealed type
- **THEN** each of HTTP 200, 400, 5xx, and network/IO failure maps to exactly one `NotificationsOutcome` member; there is NO `else`/wildcard branch emitting a generic "load failed" copy (401 is delegated to the shipped `Auth` plugin)

### Requirement: Screen state mapping covers loading, content, empty, and error

The screen SHALL render one of four visual states, all copy via `stringResource`:
- **Loading** (INITIAL load only — `isInitialLoad`, true until the first outcome arrives) → a placeholder/skeleton AND a node with `stringResource(Res.string.notifications_loading)`. A REFRESH does NOT map to Loading: the prior outcome stays mounted and only the pull-to-refresh indicator (driven by a separate `isRefreshing` flag) spins — the canonical `mobile-design-system` "list loading and refresh" split. (Amended 2026-06-10, holistic audit finding 05-#2: this requirement previously encoded the pre-split single `inFlight` flag, which tore Content down to the skeleton mid-refresh and showed two progress indicators at once.)
- **Content** (`Loaded` with non-empty items) → the notification-row list.
- **Empty** (`Loaded`, empty items) → a node with `stringResource(Res.string.notifications_empty)` ("*Belum ada notifikasi*") below the bell icon, without a button.
- **Error** (`NetworkError` or retryable `Error`) → a node with `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)`.

Every non-Content state SHALL render inside a scrollable container so the pull-to-refresh gesture remains available from Loading/Empty/Error (per `mobile-design-system` § "Pull-to-refresh is available from a non-Content state"; audit finding 05-#3).

The screen state SHALL be modeled as a Compose-free `NotificationsUiState` (data class or sealed type) plus a pure projection `notificationsUiState(outcome: NotificationsOutcome?, isInitialLoad: Boolean): NotificationsUiState` — mirroring `mobile-global-timeline`'s `globalTimelineUiState` — so the outcome→state mapping is deterministically unit-testable in commonTest without composing the UI. The projection MUST carry no PII (no `actor_user_id`/`target_id` UUIDs). There are NO rate-limit states (the notifications read endpoint carries no per-endpoint rate limit / `upsell` on the wire).

#### Scenario: Projection maps each outcome to its state

- **WHEN** the projection is invoked for `inFlight = true`, for `Loaded(non-empty)`, for `Loaded(empty)`, and for `NetworkError`
- **THEN** each call returns the corresponding loading / content / empty / error state respectively, deterministically (no wall-clock or platform dependency)

#### Scenario: Error shows network copy and a retry control

- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_error_network)` AND a clickable node whose text matches `stringResource(Res.string.cta_retry)`

### Requirement: Mark-all-read action

The screen SHALL provide a "mark all read" action: an icon button (`ic_done_all`) at the end of the top bar with `contentDescription = stringResource(Res.string.notifications_mark_all_read)` ("*Tandai semua dibaca*") and a touch target of at least 48 dp. It SHALL be shown only while the list has rows. It flips every row that is loaded at the tap to read and issues `PATCH /api/v1/notifications/read-all`. After the `{ "marked_read": <Int> }` 200 response those rows SHALL stay read, also when a load has replaced the list since the tap.

A row that a load or a further page brings while the request runs SHALL NOT be flipped by the app, because it may be newer than the request. Instead, one silent reload (§ "A changed unread count that exceeds the loaded unread rows reloads the list") SHALL ask the server which rows are read. It SHALL run after the 200 response when a load or a further page is still in flight or the list holds an unread row, and it SHALL wait for a load that is in flight to settle.

#### Scenario: Mark-all-read flips loaded rows to read

- **GIVEN** a rendered list with at least one unread row AND `PATCH /api/v1/notifications/read-all` returns 200 `{ "marked_read": 3 }`
- **WHEN** the mark-all-read action is activated
- **THEN** a `PATCH /api/v1/notifications/read-all` request is issued AND every loaded row renders as read

#### Scenario: A notification that arrives right after the tap stays unread

- **GIVEN** a list with a reload in flight that brings an unread row the server held before the tap
- **WHEN** the mark-all-read action is activated, `PATCH /api/v1/notifications/read-all` returns 200, and a new notification arrives before the reload is answered
- **THEN** after one more silent reload the older row renders as read AND the new notification renders as unread (`NotificationsViewModelTest.aRowThatArrivesAfterMarkAllRead_staysUnread_inTheReloadThatWasRunning`)

#### Scenario: The action is named and only there with rows

- **WHEN** the screen is loading, empty or failed, and then shows rows
- **THEN** no node has the description "Tandai semua dibaca" in the first three states AND one clickable node has it with rows

### Requirement: ApiClient, Repository, ViewModel wired as Koin singletons behind a testable seam

`NotificationsApiClient` and `NotificationsRepository` SHALL be registered in the commonMain Koin `mobileModule`. `NotificationsRepository` SHALL be bound behind a `NotificationsFlow` interface (`single<NotificationsFlow> { get<NotificationsRepository>() }`), so a `FakeNotificationsFlow` can drive the screen tests. This mirrors the Global/Nearby seam.

The `NotificationsViewModel` SHALL be resolved via `viewModel { … }` scoped to the shell NavEntry, so it survives bottom-nav section switches without re-fetch, mirroring the `HomeRoute`-scoped feed ViewModels. It SHALL:
- load the first page once, on first composition of the Notifikasi section;
- re-fetch on pull-to-refresh / retry;
- re-fetch when the shell's unread count changes and exceeds the loaded unread rows, per § "A changed unread count that exceeds the loaded unread rows reloads the list".

#### Scenario: Koin registers the notifications graph behind the flow interface

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt`
- **THEN** `mobileModule` declares singletons for `NotificationsApiClient` and `NotificationsRepository` AND binds `single<NotificationsFlow> { get<NotificationsRepository>() }`

#### Scenario: ViewModel loads once on construction and reloads on refresh/retry

- **GIVEN** a commonTest `NotificationsViewModel` over a `FakeNotificationsFlow`
- **WHEN** the ViewModel is constructed
- **THEN** `loadFirstPage()` is invoked exactly once AND a subsequent `reload()` invokes `loadFirstPage()` a second time

#### Scenario: Re-entering the section with an unchanged unread count does not re-fetch

- **GIVEN** `NotificationsScreen` composed with an unread count of 1 over a `FakeNotificationsFlow`, after its first load
- **WHEN** the section leaves composition and is composed again with the same unread count
- **THEN** the fetch count stays at 1

### Requirement: Test coverage for the screen, projection, and networking

The change SHALL ship: (1) a Robolectric `NotificationsScreenTest` (`mobile/app/src/androidUnitTest/...`) covering the initial render plus each of the four visual states + the mark-read-on-tap (204 + 404 no-op + transport-failure revert) + mark-all-read + read/unread visual + the no-UUID-in-tree PII assertion + the unknown-`type` fallback + missing-`body_data` rendering via a `FakeNotificationsFlow`, added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention, since the `ui-test-manifest` host activity is debug-only); (2) a commonTest `NotificationsUiStateTest` for the pure outcome→state projection AND a `NotificationsViewModel` loads-once/reload test over `FakeNotificationsFlow`; (3) MockEngine-backed `NotificationsApiClient` / `NotificationsRepository` tests verifying the endpoint path, the opaque-cursor pass-back-verbatim, the shipped-wire parsing (with the stale-spec negative-regression guard + the no-PII-in-diagnostic assertion), and the status→outcome mapping (incl. the `204`/`404` mark-read paths); (4) an iOS flow test under `mobile/app/src/iosTest/...` (mirroring `NearbyTimelineFlowIosTest`) exercising the screen on the simulator, with Kotlin/Native-legal test function names. (The Notifikasi-section badge + section-render tests live in the `mobile-home-tab-host` shell tests.)

#### Scenario: Test classes exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** `NotificationsScreenTest`, `NotificationsUiStateTest`, the `NotificationsViewModel` test, and the `NotificationsApiClient`/`Repository` MockEngine tests are discovered AND each documented state / mapping / row behavior corresponds to at least one `@Test`

#### Scenario: Screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant `tasks.withType<Test>()` exclude block lists `**/NotificationsScreenTest*` alongside the existing `*ScreenTest` exclusions AND `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: Pull-to-refresh re-fetches the first page; cursor load-more is wired

The screen SHALL provide pull-to-refresh (Material 3 `PullToRefreshBox` or equivalent) that re-invokes the first-page fetch. `next_cursor` SHALL be parsed and retained on the `Loaded` outcome AND SHALL drive cursor-based load-more per the § "Notifications list wires cursor load-more" requirement (which follows `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern"). A pull-to-refresh (or retry) reload re-fetches the first page and SHALL reset paging state — any appended later pages are dropped and the end-reached flag is cleared.

#### Scenario: Pull-to-refresh re-invokes the fetch

- **GIVEN** a `FakeNotificationsFlow` counting fetch invocations
- **WHEN** the pull-to-refresh gesture is triggered after the initial load
- **THEN** the fetch is invoked again (invocation count increases) for the first page

#### Scenario: Refresh resets paging to the first page

- **GIVEN** the notifications list with a first page plus at least one appended load-more page
- **WHEN** a pull-to-refresh reload completes
- **THEN** the list shows a fresh first page (the previously appended later pages are dropped) AND the end-reached flag is cleared so load-more can run again

### Requirement: Notifications list wires cursor load-more

`NotificationsViewModel` SHALL append subsequent notification pages via the shared load-more controller following `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern": scrolling near the end of the notifications `LazyColumn` (tag `notificationsList`) issues a follow-up `GET /api/v1/notifications` carrying the retained `cursor` (and the same `unread` filter the first page used), appends the page's notification rows below the existing list, advances the cursor, stops at a null cursor (end-reached), and shows the load-more footer / non-destructive retry-on-error per the canonical pattern. The in-place **mark-read** and **mark-all-read** optimistic mutations SHALL continue to operate over the GROWN list (a row from any appended page can be marked read, and mark-all-read flips every loaded row including appended ones). The unread-badge count remains the shell's separate concern, read by `AppShellViewModel` per `mobile-home-tab-host` (not recomputed here). The PII discipline (no `actor_user_id` / `target_id` / `body_data` rendered beyond the existing row copy; none logged) is unchanged on appended rows.

#### Scenario: Scrolling near the end issues a cursor-bearing follow-up

- **GIVEN** the notifications list loaded with a first page whose `Loaded.nextCursor = "c1"` AND a MockEngine/fake capturing requests
- **WHEN** the user scrolls near the end of the list
- **THEN** exactly one follow-up `GET /api/v1/notifications` is issued carrying `cursor=c1`

#### Scenario: Load-more preserves the first-page unread filter

- **GIVEN** the notifications first page was fetched with a specific `unread` filter value (the default unfiltered request in the shipped UI)
- **WHEN** load-more issues the follow-up `GET /api/v1/notifications`
- **THEN** the follow-up carries the SAME `unread` filter value the first page used — a regression that drops or changes `unread` on a later page (silently mixing read rows into an unread-filtered list) is rejected by an explicit assertion

#### Scenario: The second page appends below the first and advances the cursor

- **GIVEN** a fake returning a second page of notification rows with `nextCursor = "c2"` for `cursor = "c1"`
- **WHEN** load-more completes
- **THEN** the second page's rows are appended below the first page (page-1 rows retained) AND the list's current cursor is `"c2"`

#### Scenario: Mark-read works on an appended row and survives append

- **GIVEN** the notifications list with a first page and an appended second page (both holding unread rows)
- **WHEN** an unread row from the appended second page is tapped (mark-read) AND, separately, mark-all-read is invoked
- **THEN** the tapped appended row flips to read in place AND mark-all-read flips every loaded row (first- and second-page) to read AND no appended row is lost or reordered by the mutation

#### Scenario: A null cursor stops further load-more

- **GIVEN** the notifications list whose latest page returned `nextCursor = null`
- **WHEN** the user scrolls to the end again
- **THEN** no further `GET /api/v1/notifications` request is issued AND no load-more footer spinner is shown (end-reached)

#### Scenario: A load-more failure keeps the loaded rows and offers retry

- **GIVEN** the notifications list with a loaded first page AND a load-more fetch that fails (network/5xx)
- **THEN** the first-page rows remain rendered AND a non-destructive load-more error footer with a retry control is shown AND retry re-issues the `cursor`-bearing follow-up for the same cursor

### Requirement: Tapping a row marks it read and deep-links to its target

Tapping a notification row SHALL issue `PATCH /api/v1/notifications/{id}/read` and optimistically flip that row to the read state.
- A `204 No Content` response SHALL confirm success, also for a row that was already read.
- A `404` (code `not_found`: not among the caller's notifications) SHALL be treated as a no-op: the row remains or flips to read, and no error is surfaced.
- On any OTHER failure (5xx / network-IO), the optimistic flip SHALL be reverted to unread and NO blocking error surfaced (the next refresh reconciles).

In ADDITION, tapping SHALL navigate to the row's resolved deep-link destination per § "Notification tap resolves a deep-link destination from (type, target_type, target_id, actor)". Mark-read and navigation are INDEPENDENT: a tap ALWAYS issues the mark-read call (its success/failure handling above is unchanged), navigation never blocks on mark-read, and mark-read never blocks on navigation.

A tap whose by-id resolution read fails SHALL still mark the row read, SHALL surface a non-blocking "tidak tersedia" affordance (a transient message, NOT a modal, NOT a full-screen error), and SHALL NOT navigate. This covers:
- a `post` target (`GET /api/v1/posts/{id}`);
- a `reply` target (`GET /api/v1/replies/{id}/post`);
- a `chat_message_redacted` conversation (`GET /api/v1/conversations/{id}`).

The affordance copy SHALL be keyed by the target kind: "Postingan tidak tersedia" for post and reply targets, "Percakapan tidak tersedia" for the redacted-chat conversation. A row whose type has no in-app destination (the no-target informational types) SHALL navigate nowhere and remain mark-read-only.

The navigation SHALL be delivered as a consumed-once signal: a nullable field on the screen's state, cleared after first delivery, NOT a `Channel`/`SharedFlow` event bus (docs/11 § 2.2). It therefore does NOT re-fire on recomposition or configuration change. No `actor_user_id` / `target_id` / `conversation_id` SHALL be rendered in any UI node nor logged as part of resolving or performing the navigation (they are route payload or path params only).

#### Scenario: Tapping an unread row marks it read

- **GIVEN** a `FakeNotificationsFlow`/MockEngine where `PATCH /api/v1/notifications/{id}/read` returns 204 AND a rendered unread row
- **WHEN** the row is tapped
- **THEN** a `PATCH /api/v1/notifications/{id}/read` request is issued for that row's `id` AND the row renders as read

#### Scenario: 404 on mark-read is a silent no-op

- **GIVEN** `PATCH /api/v1/notifications/{id}/read` returns `404 { "error": { "code": "not_found" } }`
- **WHEN** the row is tapped
- **THEN** no blocking error is surfaced AND the row renders as read (idempotent-looking)

#### Scenario: Transport failure reverts the optimistic flip

- **GIVEN** `PATCH /api/v1/notifications/{id}/read` returns HTTP 500 (or throws `IOException`) AND a rendered unread row
- **WHEN** the row is tapped (optimistically flipped to read)
- **THEN** the row reverts to the unread state AND no blocking error is surfaced

#### Scenario: A post-target tap marks read and navigates to post detail

- **GIVEN** a rendered unread `post_liked` row with `target_type = "post"`, `target_id = "<P>"` AND a fetch seam where `GET /api/v1/posts/<P>` resolves to a visible post
- **WHEN** the row is tapped
- **THEN** the mark-read call is issued for the row AND the resolved post-detail destination (`onOpenPost`) is invoked exactly once AND no post `target_id` UUID appears in any rendered UI node

#### Scenario: A post-target whose fetch is unavailable marks read with no navigation

- **GIVEN** a rendered unread `post_liked` row whose `GET /api/v1/posts/{target_id}` returns `404 post_not_found` (or any non-200 / IO failure)
- **WHEN** the row is tapped
- **THEN** the row is marked read AND a non-blocking "Postingan tidak tersedia" affordance is shown AND NO navigation destination is invoked

#### Scenario: The unavailable affordance copy is keyed by target kind

- **GIVEN** a `chat_message_redacted` row whose conversation read fails
- **WHEN** the row is tapped in the rendered `NotificationsScreen`
- **THEN** the transient affordance renders "Percakapan tidak tersedia" (NOT "Postingan tidak tersedia") AND it is cleared after display (consumed once)

### Requirement: Notification tap resolves a deep-link destination from (type, target_type, target_id, actor)

The mobile app SHALL resolve a tapped notification to a deep-link destination as a pure function of its `(type, target_type, target_id, actor_user_id, body_data)` fields. It SHALL follow the canonical addressing model in `docs/05-Implementation.md` § Notifications: the outer `(target_type, target_id)` pair is the deep-link address, and `body_data` supplies only what that pair cannot. The resolution SHALL map:

- **`target_type = "post"`** (the `post_liked`, `post_replied`, and `post_auto_hidden`-on-a-post cases) → fetch the post by `target_id`, and on a visible result go to the post-detail destination (`onOpenPost`). When `body_data.reply_id` is a non-blank string (the `post_replied` catalog field), the resolved `PostDetailTarget` SHALL carry it as `focusReplyId`; otherwise `focusReplyId` is `null`.
- **`target_type = "reply"`** (the dynamic reply case of `post_auto_hidden`) → fetch the parent post via `GET /api/v1/replies/{target_id}/post`, and on a visible result go to the post-detail destination with `focusReplyId = target_id`. See § "Reply-target and actor-less chat notifications deep-link via by-id reads".
- **`followed`** (`target_type` absent, `actor_user_id` present) → the actor's profile destination (`onOpenProfile(actor_user_id)`), with NO fetch (the profile screen fetches its own data).
- **`chat_message`** (`target_type = "message"`, `actor_user_id` present) → the chat-thread destination, addressed by `body_data.conversation_id`.
  - The notifications wire's actor identity (`actor_username` / `actor_display_name`) carries no Premium flag and is masked under a block, so the resolution SHALL fetch the partner's display identity via the SHIPPED `user-profile-read` read (`GET /api/v1/users/{actor_user_id}`; the sender of a 1:1 chat message IS the partner).
  - It SHALL then invoke `onOpenChatThread(conversation_id, partnerUsername, partnerDisplayName, partnerIsPremium)`, where `partnerIsPremium` is the read's `isPremium` (the thread header's Premium badge).
  - If that profile fetch fails (`404`/IO), the resolution SHALL still invoke `onOpenChatThread(conversation_id, "", "", false)`. The conversation (messages) is independently valid, so the thread top bar degrades to its existing blank-name placeholder rather than blocking a reachable conversation.
- **`chat_message_redacted`** (`target_type = "message"`, `actor_user_id` = NULL, `body_data.conversation_id` present) → fetch the conversation via `GET /api/v1/conversations/{conversation_id}`, and on success go to the chat-thread destination with the read partner fields. On failure there is NO destination and the "Percakapan tidak tersedia" affordance shows. See § "Reply-target and actor-less chat notifications deep-link via by-id reads". A `chat_message` row whose sender account was since hard-deleted (`actor_user_id` set NULL by the column's `ON DELETE SET NULL`) is indistinguishable from it on the wire and takes this same path.
- **`appeal_decided`** (`target_type = "appeal"`, `actor_user_id` = NULL) → the appeal-screen destination (`onOpenAppeal()`), with NO fetch and NO payload. The appeal screen reads the caller's own latest appeal status itself (the `target_id` appeal UUID is NOT used as a route key).
- **Every no-target informational type** (`subscription_billing_issue`, `subscription_expired`, `account_action_applied`, `data_export_ready`, `privacy_flip_warning`, `username_release_scheduled`, `apple_relay_email_changed`) → NO destination (non-navigating).

An unknown/future `type`, or a row missing the field its mapping requires (e.g. a `message` row without `body_data.conversation_id`, or a `reply` row without `target_id`), SHALL resolve to NO destination with no crash. The resolution SHALL use `actor_user_id` / `target_id` / `conversation_id` / `reply_id` ONLY as destination payload or fetch path params, never rendering or logging them. The resolved `partnerUsername` / `partnerDisplayName` are display strings, NOT UUIDs.

Because those ids become URL path segments and a push tap can deliver an arbitrary payload, the resolution SHALL treat an id that is not path-safe (anything outside `[A-Za-z0-9_-]`, e.g. `..`, `/` or `%`) as missing. A row whose required id is not path-safe resolves to NO destination, so no request is built from it.

#### Scenario: followed resolves to the actor's profile with no fetch

- **GIVEN** a `followed` row with `actor_user_id = "<A>"` and no `target_id`
- **WHEN** the row is tapped
- **THEN** the profile destination is invoked with `<A>` AND no `GET /api/v1/posts/...` fetch is issued AND `<A>` is not rendered in any UI node

#### Scenario: A path-unsafe id resolves to no destination

- **GIVEN** a `reply` row whose `target_id` is `"../users/me"`, OR a `chat_message_redacted` row whose `body_data.conversation_id` is `"%2e%2e"`
- **WHEN** the row (or the matching push) is tapped
- **THEN** it resolves to NO destination AND no by-id read is issued

#### Scenario: post_replied focuses the reply named by body_data.reply_id

- **GIVEN** a `post_replied` row with `target_type = "post"`, `target_id = "<P>"`, `body_data = {"reply_id":"<R>","reply_excerpt":"…"}` AND `GET /api/v1/posts/<P>` resolving to a visible post
- **WHEN** the row is tapped
- **THEN** the post-detail destination is invoked with a `PostDetailTarget` for `<P>` whose `focusReplyId = "<R>"`; a `post_liked` row (no `reply_id`) resolves with `focusReplyId = null`

#### Scenario: chat_message resolves the partner profile then navigates to the thread

- **GIVEN** a `chat_message` row with `target_type = "message"`, `actor_user_id = "<A>"`, `body_data = {"conversation_id":"<C>"}` AND a `GET /api/v1/users/<A>` returning `username`/`displayName`
- **WHEN** the row is tapped
- **THEN** the chat-thread destination is invoked with conversation `<C>` and the fetched `partnerUsername`/`partnerDisplayName` AND neither `<A>` nor `<C>` is rendered in any UI node

#### Scenario: a chat_message whose partner fetch fails still opens the thread

- **GIVEN** a `chat_message` row whose `GET /api/v1/users/{actor_user_id}` returns `404` (or IO failure) and `body_data = {"conversation_id":"<C>"}`
- **WHEN** the row is tapped
- **THEN** the chat-thread destination is invoked with conversation `<C>` and empty partner display fields (the conversation is reachable; the thread top bar renders its existing blank-name placeholder) AND no blocking error is surfaced

#### Scenario: chat_message_redacted (no actor) resolves via the conversation read

- **GIVEN** a `chat_message_redacted` row with `target_type = "message"`, `actor_user_id = NULL`, and `body_data = {"conversation_id":"<C>"}`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND `GET /api/v1/conversations/<C>` is issued (NOT `GET /api/v1/users/...`) AND on success the chat-thread destination is invoked with `<C>` and the read partner fields

#### Scenario: appeal_decided resolves to the appeal screen with no fetch

- **GIVEN** an `appeal_decided` row with `target_type = "appeal"`, `target_id = "<P>"`, `actor_user_id = NULL`, and `body_data = {"decision":"approved"}`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the appeal destination (`onOpenAppeal`) is invoked exactly once AND no `GET /api/v1/posts/...` or `GET /api/v1/users/...` fetch is issued AND `<P>` is not rendered in any UI node

#### Scenario: an informational no-target row navigates nowhere

- **GIVEN** a `subscription_expired` row with no `target_type` and no actionable target
- **WHEN** the row is tapped
- **THEN** the row is marked read AND no navigation destination is invoked

#### Scenario: an unknown type or a message row missing conversation_id navigates nowhere

- **GIVEN** a row whose `type` is an unrecognized/future value, OR a `target_type = "message"` row whose `body_data` has no `conversation_id`
- **WHEN** the row is tapped
- **THEN** no navigation destination is invoked AND no crash occurs (the tap still marks read)

#### Scenario: a second tap supersedes an in-flight resolution

- **GIVEN** a tapped post-target row A whose by-id fetch is still in flight
- **WHEN** a second post-target row B is tapped before A resolves
- **THEN** A's resolution is superseded/cancelled (its `CancellationException` is swallowed, never surfaced) AND only B's resolved destination is invoked (no double-navigation)

### Requirement: A post-target notification resolves to a PostDetailTarget via the full-projection single-post fetch

The mobile app SHALL resolve a `post`-target notification to a `PostDetailTarget` by fetching `GET /api/v1/posts/{target_id}` (the shipped `single-post-read` capability) through the existing `SinglePostApiClient`, extended with a full-projection read that decodes the deployed `SinglePostResponse` wire's **MIXED case** exactly: bare camelCase `id`, `authorUsername`, `authorDisplayName`, `content`, `createdAt`, and `@SerialName` **snake_case** `city_name` (→ `cityName`), `liked_by_viewer` (→ `likedByViewer`), `reply_count` (→ `replyCount`). It MUST NOT decode those three as bare camelCase — an all-camelCase DTO silently parses `cityName = ""`, `likedByViewer = false`, `replyCount = 0` on the real wire (the timeline-DTO mixed-case footgun). The read maps these to a `PostDetailTarget` with `distanceM = null` (the by-id projection omits coordinates). A `200` SHALL yield a `Success` carrying the mapped `PostDetailTarget`; a `404 post_not_found`, any other non-`200`, or a transport/IO failure SHALL yield the graceful `Unavailable` (mirroring the existing `SinglePostApiResult` discipline). `CancellationException` SHALL be rethrown (never mapped to a failure); `401` is owned by the `Auth` plugin. The full-projection read SHALL decode NO author UUID and NO coordinate field (the projection carries none — no-PII), and SHALL NOT alter the existing minimal `content`/`editedAt`/`isAuthor` projection the post-detail refresh consumes.

#### Scenario: a 200 mixed-case response maps to a PostDetailTarget with null distance

- **GIVEN** a MockEngine returning `200` for `GET /api/v1/posts/<P>` with the deployed mixed-case body — bare camelCase `id`/`authorUsername`/`authorDisplayName`/`content`/`createdAt` AND snake_case `"city_name"`/`"liked_by_viewer"`/`"reply_count"` keys
- **WHEN** the full-projection fetch runs for `<P>`
- **THEN** it returns a `Success` whose `PostDetailTarget` carries the parsed `content` / `cityName` (from `city_name`) / `createdAt` / `likedByViewer` (from `liked_by_viewer`) / `replyCount` (from `reply_count`) / `authorUsername` / `authorDisplayName` AND `distanceM` is `null`

#### Scenario: an all-camelCase body does NOT bind the snake_case fields (regression guard)

- **GIVEN** a MockEngine returning `200` with an all-camelCase body that uses `cityName`/`likedByViewer`/`replyCount` keys (the wrong shape)
- **WHEN** the full-projection fetch runs
- **THEN** the test asserts those three fields do NOT populate from the camelCase keys (proving the DTO binds the snake_case `@SerialName`, so a regression to an all-camelCase DTO would fail this test rather than silently yielding `cityName=""`/`likedByViewer=false`/`replyCount=0`)

#### Scenario: a 404 (or non-200 / IO) yields Unavailable

- **GIVEN** a MockEngine returning `404 post_not_found` (or `500`, or throwing `IOException`) for `GET /api/v1/posts/<P>`
- **WHEN** the full-projection fetch runs for `<P>`
- **THEN** it returns `Unavailable` AND no exception propagates to the caller

#### Scenario: the minimal post-detail projection is undisturbed

- **WHEN** inspecting `SinglePostApiClient`
- **THEN** the existing minimal `content`/`editedAt`/`isAuthor` read used by post-detail refresh still exists and is unchanged AND the new full-projection read is a distinct method/result (the two do not share a decoded type that would force coordinate/UUID fields onto either)

### Requirement: NotificationsScreen exposes hoisted deep-link callbacks wired through the shell

`NotificationsScreen` SHALL expose hoisted navigation callbacks — `onOpenPost: (PostDetailTarget) -> Unit`, `onOpenProfile: (userId: String) -> Unit`, `onOpenChatThread: (conversationId: String, partnerUsername: String, partnerDisplayName: String, partnerIsPremium: Boolean) -> Unit`, and `onOpenAppeal: () -> Unit` — and SHALL invoke them by consuming the `NotificationsViewModel`'s consumed-once nav signal; the screen itself SHALL remain navigation-free (it holds no back-stack reference). `AppShellScreen` SHALL stop invoking `NotificationsScreen()` bare and instead forward its already-hoisted `onOpenPost` / `onOpenProfile` callbacks plus a `onOpenChatThread` callback wired (via `appEntryProvider`) to a `ChatThreadRoute(conversationId, partnerUsername, partnerDisplayName, partnerIsPremium)` push onto the root back stack, and an `onOpenAppeal` callback wired (via `appEntryProvider`) to an `AppealRoute` push onto the root back stack. No new `NavKey` SHALL be declared for these destinations — they reuse the shipped `PostDetailRoute`, `ProfileRoute`, `ChatThreadRoute`, and `AppealRoute`. The push-tap consumer (`PushTapNavigationEffect`) consumes the SAME shared resolver and SHALL push the same route for each resolved target (including `AppealRoute`).

#### Scenario: the shell no longer invokes NotificationsScreen bare

- **WHEN** inspecting `AppShellScreen`'s Notifikasi section
- **THEN** `NotificationsScreen` is invoked WITH the `onOpenPost` / `onOpenProfile` / `onOpenChatThread` / `onOpenAppeal` callbacks (not bare) AND each callback is wired to a root-stack push of the corresponding existing route

#### Scenario: navigation is a consumed-once signal

- **GIVEN** a notification whose tap resolves to a destination
- **WHEN** the row is tapped once AND the screen subsequently recomposes (or the configuration changes)
- **THEN** the destination callback is invoked exactly once (the consumed-once nav signal is cleared after first delivery, not re-emitted on recomposition)

#### Scenario: no new NavKey is introduced

- **WHEN** inspecting the change's NavKey declarations
- **THEN** no new `NavKey` type is added (the deep-links reuse the shipped `PostDetailRoute`, `ProfileRoute`, `ChatThreadRoute`, and `AppealRoute`)

### Requirement: NotificationsScreen state is exposed as one uiState StateFlow from the entry-scoped ViewModel

`NotificationsViewModel` SHALL expose exactly ONE `uiState: StateFlow<NotificationsUiState>`, produced via `combine(_outcome, _isInitialLoad) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationsUiState.Loading)`. Its projection delegates to the unchanged pure `notificationsUiState(outcome, isInitialLoad)` function (reused, not reimplemented), so the outcome→state mapping is owned by the ViewModel and is NOT recomputed in the composable.

The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState`, which projects to `Loading` until the first outcome arrives. It SHALL NOT be a separate public flow.

The raw fetched `NotificationsOutcome` SHALL remain exposed as the ViewModel's domain-state seam. It carries the unprojected read-state + cursor paging and is read by the optimistic mark-read / mark-all-read mutations, the load-more controller, the deep-link resolution, and the white-box ViewModel tests. It is NOT a screen-rendered `XxxUiState`.

These independently-varying signals SHALL remain SEPARATE flows, NOT folded into `uiState` (per docs/11 §2.2, "data class when fields vary independently" and "one-shot events are nullable state fields"):
- `isRefreshing` (the pull-to-refresh indicator);
- `isLoadingMore` / `loadMoreError` (the footer);
- the consumed-once deep-link signals `pendingNavTarget`, `targetUnavailable`, and `resolvingRowId`.

`targetUnavailable` is a nullable `UnavailableTarget` (`POST` / `CONVERSATION`) naming which "tidak tersedia" copy to show, cleared via `onTargetUnavailableConsumed()`.

`NotificationsScreen` SHALL collect the single `uiState` (plus those separate signals) via `collectAsStateWithLifecycle()`. It SHALL NOT recompute `notificationsUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows. All observable behavior SHALL be preserved exactly: the four content states + transitions, the optimistic read mutations, the deep-link resolution, the PII discipline, and the section-switch survival.

#### Scenario: VM exposes one uiState StateFlow via stateIn delegating to the pure projection

- **WHEN** inspecting `NotificationsViewModel`
- **THEN** it exposes a single `uiState: StateFlow<NotificationsUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationsUiState.Loading)` AND for the held `(outcome, isInitialLoad)` its value equals `notificationsUiState(outcome, isInitialLoad)` (the pure function is reused, not reimplemented) AND the initial-load flag is NOT exposed as a separate public flow

#### Scenario: uiState retains the resolved state across a fresh collector (configuration-change proxy)

- **GIVEN** a `NotificationsViewModel` whose load resolved to a `Loaded` outcome so `uiState.value` is `Content`
- **WHEN** the screen composition is recreated (the configuration-change case) and a fresh `backgroundScope` collector re-collects the same entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` is still `Content` (the outcome was retained by the entry-scoped ViewModel, not reset to `Loading`)

#### Scenario: A refresh keeps Content and toggles only isRefreshing

- **GIVEN** a `NotificationsViewModel` that has loaded a non-empty `Loaded` outcome (so `uiState.value` is `Content`) AND a `backgroundScope` collector on `uiState`
- **WHEN** `reload()` is invoked and is in flight
- **THEN** `isRefreshing` is `true` AND `uiState.value` stays `Content` (it does NOT revert to `Loading`); on completion `isRefreshing` returns to `false`

#### Scenario: NotificationsScreen observes the single uiState, not a composition-local projection

- **WHEN** inspecting `NotificationsScreen` in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/notifications/NotificationsScreen.kt`
- **THEN** the screen collects the ViewModel's single `uiState` (plus the separate `isRefreshing` / footer / deep-link signals) via `collectAsStateWithLifecycle()` AND does NOT recompute `notificationsUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows

#### Scenario: targetUnavailable names the kind and is consumed once

- **GIVEN** a `NotificationsViewModel` whose reply-target resolution and whose redacted-chat resolution each fail
- **WHEN** each row is tapped in turn and the screen calls `onTargetUnavailableConsumed()` after each display
- **THEN** `targetUnavailable` is `POST` after the reply-target tap, then `null` after consumption, then `CONVERSATION` after the redacted-chat tap, then `null` again

### Requirement: appeal_decided row renders decision-keyed copy

An `appeal_decided` notification row SHALL render copy keyed by `body_data.decision` via `:shared:resources` `stringResource`: `"approved"` → the approved copy (`notif_appeal_approved`, "Banding kamu diterima — akunmu aktif kembali"), `"rejected"` → the rejected copy (`notif_appeal_rejected`, "Banding kamu ditolak"), and an absent / non-string / unknown `decision` → a neutral appeal copy (`notif_appeal_decided`, "Ada keputusan atas banding kamu") — never the generic `notif_generic` fallback and never a crash. The row SHALL render no excerpt (the `body_data` carries none) and SHALL NOT render the `target_id` appeal UUID or any decision reason.

#### Scenario: approved appeal_decided row renders the approved copy

- **GIVEN** an `appeal_decided` row with `body_data = {"decision":"approved"}`
- **WHEN** the row is rendered
- **THEN** it shows the `notif_appeal_approved` copy AND no UUID is rendered

#### Scenario: rejected appeal_decided row renders the rejected copy

- **GIVEN** an `appeal_decided` row with `body_data = {"decision":"rejected"}`
- **WHEN** the row is rendered
- **THEN** it shows the `notif_appeal_rejected` copy

#### Scenario: appeal_decided row without a decision renders the neutral appeal copy

- **GIVEN** an `appeal_decided` row with `body_data = {}`
- **WHEN** the row is rendered
- **THEN** it shows the `notif_appeal_decided` copy AND no exception is thrown

### Requirement: Reply-target and actor-less chat notifications deep-link via by-id reads

The two cases `mobile-notifications-deep-link-targets` deferred SHALL now navigate. Each resolves through a backend by-id read, because the notification row alone cannot build the destination route.

**Reply targets.** A `target_type = "reply"` notification (the dynamic reply case of `post_auto_hidden`) SHALL resolve its parent post via `GET /api/v1/replies/{target_id}/post` (`single-post-read`), decoded with the SAME full-projection mixed-case DTO and `toPostTargetResolution()` mapping as `GET /api/v1/posts/{id}`. On success it SHALL invoke the post-detail destination with a `PostDetailTarget` whose `focusReplyId` is the reply id. On failure (the route's constant `404 post_not_found`, any non-200, or an IO failure) the row SHALL be marked read, the non-blocking "Postingan tidak tersedia" affordance SHALL show, and NO navigation SHALL occur.

**Redacted chat.** A `chat_message_redacted` notification (`target_type = "message"`, `actor_user_id = NULL`, `body_data.conversation_id` present) SHALL resolve the partner display identity via `GET /api/v1/conversations/{conversation_id}` (`chat-conversations`). On success it SHALL invoke `onOpenChatThread(conversation_id, partner.username, partner.display_name, partner.is_premium)`. On failure (`404`, any non-200, or an IO failure) the row SHALL be marked read, a non-blocking "Percakapan tidak tersedia" affordance SHALL show, and NO navigation SHALL occur. A blank-partner thread is deliberately NOT opened: a failed read means the caller cannot load the conversation.

`target_id`, `conversation_id`, and the partner `id` SHALL be used ONLY as fetch path params or route payload. They SHALL never be rendered in any UI node nor logged.

#### Scenario: a reply-target auto-hidden notification opens the parent post focused on the reply

- **GIVEN** a `post_auto_hidden` row with `target_type = "reply"`, `target_id = "<R>"` AND a fetch seam where `GET /api/v1/replies/<R>/post` returns the parent post `<P>`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the post-detail destination is invoked exactly once with a `PostDetailTarget` for `<P>` whose `focusReplyId = "<R>"` AND `<R>` is not rendered in any UI node

#### Scenario: a reply-target whose parent read fails shows Postingan tidak tersedia

- **GIVEN** a `target_type = "reply"` row whose `GET /api/v1/replies/{target_id}/post` returns `404 post_not_found` (or a non-200 / IO failure)
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the "Postingan tidak tersedia" affordance is shown AND no navigation destination is invoked

#### Scenario: an actor-less chat_message_redacted notification opens the thread with the read partner

- **GIVEN** a `chat_message_redacted` row with `actor_user_id = NULL`, `body_data = {"conversation_id":"<C>"}` AND a seam where `GET /api/v1/conversations/<C>` returns partner `username`/`display_name`/`is_premium`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the chat-thread destination is invoked exactly once with `<C>` and the read partner fields AND no `GET /api/v1/users/...` fetch is issued AND `<C>` is not rendered in any UI node

#### Scenario: a chat_message_redacted whose conversation read fails shows Percakapan tidak tersedia

- **GIVEN** a `chat_message_redacted` row whose `GET /api/v1/conversations/{conversation_id}` returns `404` (or a non-200 / IO failure)
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the "Percakapan tidak tersedia" affordance is shown AND no navigation destination is invoked

### Requirement: Notification row renders type-keyed actor-named copy with a generic fallback, with no UUID, tolerating every enum value

Each notification row SHALL render type-keyed Bahasa Indonesia copy via `stringResource`, derived from `NotificationDto.type` plus `body_data` excerpts (e.g. `post_excerpt`, `reply_excerpt`, `preview`). For the four actor-bearing types the row SHALL name the actor: `post_liked` → "{name} menyukai postingan kamu", `post_replied` → "{name} membalas postingan kamu", `followed` → "{name} mulai mengikuti kamu", `chat_message` → "Pesan baru dari {name}" (formatted `:shared:resources` strings `notif_post_liked_actor` / `notif_post_replied_actor` / `notif_followed_actor` / `notif_chat_message_actor`), with `{name}` rendered bold (mockup frame 4) at the placeholder position and wrapped in invisible Unicode isolate marks (U+2068 … U+2069), so a right-to-left name cannot change the line's paragraph direction. `{name}` SHALL be the item's `actor_display_name` when non-blank, else its `actor_username` when non-blank; when both are null/blank (system row, or an actor the backend masked — deleted / shadow-banned / blocked either way) the row SHALL render the existing generic-actor copy ("Seseorang …" / "Pesan baru"). The `NotificationRow` projection carries the resolved name as a display string (`actorName`), never the UUID. Rows SHALL NEVER render the raw `actor_user_id` or `target_id` UUID in any UI node, nor log it. The row SHALL map at minimum `post_liked`, `post_replied`, `followed`, `post_auto_hidden`, and `chat_message` to distinct copy, and SHALL render a safe generic fallback (e.g. "Notifikasi baru") for the remaining reserved `type` values AND for any unknown/future `type` value (no crash). A `username_release_scheduled` row SHALL read "Username lama kamu akan dilepas pada {date}." (`notif_username_release_scheduled`), with `{date}` the local date of `body_data.released_at`, and "Username lama kamu akan segera dilepas." (`notif_username_release_scheduled_soon`) when that value is absent; it is never the generic fallback. A row's read/unread state (derived from `read_at`) SHALL be visually distinct. A row whose `body_data` is missing its expected excerpt key SHALL render the base type copy without crashing.

#### Scenario: actor_user_id and target_id UUIDs are not in the rendered tree

- **GIVEN** a loaded `post_liked` row with `actor_user_id = "11111111-1111-1111-1111-111111111111"`, `target_id = "22222222-2222-2222-2222-222222222222"`, and `body_data = {"post_excerpt":"halo dunia"}`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains NO node whose text contains either UUID AND contains the generic `post_liked` copy AND the excerpt "halo dunia"

#### Scenario: Unknown type renders the generic fallback without crashing

- **WHEN** a row has `type = "some_future_type"` not in the known set
- **THEN** the row renders the generic fallback copy (`stringResource`) AND no exception is thrown

#### Scenario: A username change names the date the old username is released

- **GIVEN** a `username_release_scheduled` row with `body_data = {"old_username":"nama_lama","released_at":"2027-01-23T01:44:33.171095Z"}` and a second one with `body_data = {}`
- **WHEN** the rows are rendered
- **THEN** the first reads "Username lama kamu akan dilepas pada 23 Jan 2027." AND the second reads "Username lama kamu akan segera dilepas." AND neither shows the generic fallback

#### Scenario: Missing body_data excerpt renders base copy without crashing

- **WHEN** a `post_liked` row has `body_data = {}` (no `post_excerpt` key)
- **THEN** the row renders the base `post_liked` copy AND no exception is thrown

#### Scenario: Read vs unread rows are visually distinct

- **GIVEN** one row with `read_at = null` and one with `read_at` set
- **THEN** the two rows render with a distinguishable read/unread treatment (e.g. an unread indicator present on the first and absent on the second)

#### Scenario: A visible actor's display name is rendered in the copy

- **GIVEN** a loaded `post_liked` row with `actor_display_name = "Bob Builder"` and `actor_username = "bob_x"`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains the text "Bob Builder menyukai postingan kamu" with "Bob Builder" in a bold span AND does not contain "Seseorang"

#### Scenario: Username is the fallback when the display name is blank

- **GIVEN** a loaded `followed` row with `actor_display_name = ""` and `actor_username = "bob_x"`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains "bob_x mulai mengikuti kamu"

#### Scenario: chat_message names the sender, bolding the name slot

- **GIVEN** a loaded `chat_message` row with `actor_display_name = "Pesan"` (a name that also occurs in the surrounding copy)
- **WHEN** the row is rendered
- **THEN** the rendered tree contains "Pesan baru dari Pesan" (the isolate marks aside) AND the bold span covers exactly the trailing name slot, not the leading word "Pesan"

#### Scenario: A masked or absent identity falls back to the generic copy

- **GIVEN** a loaded `post_replied` row with an `actor_user_id` but no `actor_username` and no `actor_display_name`
- **WHEN** the row is rendered
- **THEN** the rendered tree contains the generic `post_replied` copy ("Seseorang membalas postingan kamu") AND no UUID

#### Scenario: The projection resolves the actor name display-name-first

- **WHEN** `notificationsUiState` projects items with (display "Bob Builder", username "bob_x"), (display blank, username "bob_x"), and (neither)
- **THEN** the rows' `actorName` values are `"Bob Builder"`, `"bob_x"`, and `null` respectively

### Requirement: Notification rows are grouped under Baru and Sebelumnya headers

The notifications list SHALL render its rows in two groups (mockup frame 4):
- **"Baru"** (`stringResource(Res.string.notifications_group_new)`) over the unread rows (`read_at == null`);
- then **"Sebelumnya"** (`stringResource(Res.string.notifications_group_earlier)`) over the read rows.

Each group SHALL keep the server's newest-first order. A group with no rows SHALL render no header. Every row SHALL end in a 1 dp line over the full width, and the groups SHALL have no divider of their own. Each header SHALL be a bold heading in the `rowSmall` text style (`semantics { heading() }`): primary for "Baru", `onSurfaceVariant` for "Sebelumnya".

The grouping SHALL be computed in the Compose-free projection: `NotificationsUiState.Content.groups`, derived from `rows` by a pure `groupNotificationRows(rows)`. That keeps it deterministic and unit-testable in commonTest.

The canonical source for this grouping is mockup frame 4. `docs/02`, `docs/03` and the shipped specs carry no grouping rule, and the operator chose the frame-4 layout literally on 2026-12-11. Two consequences of grouping by read state are deliberate:
- an old unread row sits above newer read rows;
- a row moves to "Sebelumnya" once it is marked read.

A row whose read state flips (tap-to-read, mark-all-read) SHALL move to the "Sebelumnya" group on the next projection. Rows and headers animate the move with `Modifier.animateItem()`.

#### Scenario: Unread rows sit under Baru, read rows under Sebelumnya, each in server order

- **GIVEN** a `Loaded` outcome whose items are, in server order, unread `a`, read `b`, unread `c`, read `d`
- **WHEN** `notificationsUiState` projects it
- **THEN** `Content.groups` is `[NEW: a, c]` then `[EARLIER: b, d]`

#### Scenario: An old unread row sits above newer read rows

- **GIVEN** a `Loaded` outcome in server order: read `r-new` (newest), read `r-mid`, unread `u-old` (oldest)
- **WHEN** `notificationsUiState` projects it
- **THEN** the rows display in the order `u-old`, `r-new`, `r-mid` AND the first group is `NEW`

#### Scenario: An empty group renders no header

- **GIVEN** a loaded inbox where every row is read
- **WHEN** the screen renders
- **THEN** the "Sebelumnya" header is shown AND no "Baru" header node exists

#### Scenario: The screen renders the two headers over their rows

- **GIVEN** a loaded inbox with one unread and one read row
- **WHEN** the screen renders
- **THEN** a "Baru" heading renders above the unread row AND a "Sebelumnya" heading renders above the read row

#### Scenario: A row marked read moves to Sebelumnya

- **GIVEN** a projected `Content` holding two unread rows `n1` and `n2`
- **WHEN** `n1`'s `read_at` is set and the outcome is projected again
- **THEN** `Content.groups` is `[NEW: n2]` then `[EARLIER: n1]`

#### Scenario: Mark-all-read empties Baru into Sebelumnya

- **GIVEN** the screen showing two unread rows under "Baru" and no "Sebelumnya" header
- **WHEN** the mark-all-read action is activated
- **THEN** the "Baru" header is gone AND a "Sebelumnya" header renders above every row

### Requirement: A changed unread count that exceeds the loaded unread rows reloads the list

`AppShellScreen` SHALL pass the shell's unread-badge count (`AppShellUiState.unreadCount`) to `NotificationsScreen(unreadCount = …)`. The screen SHALL forward it to the entry-scoped ViewModel with `LaunchedEffect(viewModel, unreadCount) { viewModel.onUnreadCount(unreadCount) }`, the same parameter → VM bridge as the feed ViewModels' `onFeedReloadKey`.

`NotificationsViewModel.onUnreadCount(count)` SHALL behave as follows:
- **The first report SHALL only be recorded.** The construction load is already current.
- **On a later report, it SHALL reload the list, starting at page 1, when both hold:**
  - (a) the count differs from the previously reported count;
  - (b) the count exceeds the number of unread rows in the loaded outcome.
- **An unchanged count SHALL NOT re-fetch**, except after a failed reload (below). A plain section switch therefore costs no request.
- **A count the loaded unread rows already cover SHALL NOT re-fetch.**
- **A qualifying report that arrives while a load or refresh is in flight SHALL queue exactly one trailing reload.** It SHALL NOT start a concurrent fetch. The trailing reload runs when that load settles, and only if the last reported count still exceeds the settled load's unread rows.

**The reload SHALL cover the loaded rows and SHALL be silent**, because the user may be reading far down (`mobile-home-tab-host` § "A section returns as it was left"):
- It SHALL follow the cursor until it holds the last loaded row or a row older than it, or until the list ends. It SHALL then replace the list once, so a user further down stays on the row they were reading.
- `isRefreshing` SHALL stay false and the list SHALL stay mounted. A pull or a retry during the reload is absorbed.
- Load-more SHALL keep working while the reload runs, and paging SHALL be reset only when the list is replaced. A further page that is in flight at that moment, or had failed, SHALL be requested again with the new cursor.
- A row that is read in the loaded list SHALL stay read in the new one, so a row the user opened during the reload does not turn unread again.
- When any of its requests fails with a retryable error, a loaded list that has rows SHALL stay as it is, and the next report for which (b) holds SHALL reload even if the count has not changed. A list without rows SHALL show the error state. An expired session SHALL be handled as in every other load.

A pull-to-refresh and a retry SHALL still fetch page 1 only and reset paging.

The baseline is the loaded unread rows, not the previous count. The shell count is re-read only on leaving Notifikasi, on resume and on push arrival, so it stays stale-high while rows are read in the section. A push after reading everything here can report a count lower than the last one and still name rows the list lacks.

Two limits are accepted:
- **A net-zero change between reports does not reload.** For example, one row is read on another device while one new notification arrives.
- **A pull-to-refresh can return a row as unread while its mark-read PATCH is still in flight.** The next reload corrects it.

#### Scenario: A lit badge over a stale empty list reloads it on entry

- **GIVEN** the shell whose Notifikasi list loaded empty, and the user moves to another section
- **WHEN** the badge count rises to 1 (a resume re-read) and the user opens Notifikasi again
- **THEN** the list re-fetches page 1 AND shows the new row AND "Belum ada notifikasi" is not shown

#### Scenario: The first report is only recorded

- **GIVEN** a freshly constructed `NotificationsViewModel` (its construction load ran)
- **WHEN** `onUnreadCount(2)` is the first report
- **THEN** `loadFirstPage()` has been invoked exactly once

#### Scenario: An unchanged count does not re-fetch on a section switch

- **GIVEN** a ViewModel whose last report was 3 and whose loaded page holds 1 unread row
- **WHEN** `onUnreadCount(3)` is reported again (twice)
- **THEN** no further `loadFirstPage()` call is made

#### Scenario: A count the loaded unread rows cover does not re-fetch

- **GIVEN** a ViewModel with 2 loaded unread rows whose last report was 3
- **WHEN** `onUnreadCount(2)` and then `onUnreadCount(0)` are reported
- **THEN** no further `loadFirstPage()` call is made

#### Scenario: A push after reading everything here reloads even though the count dropped

- **GIVEN** a ViewModel with 3 loaded unread rows, a last report of 3, and every row then marked read in the section
- **WHEN** `onUnreadCount(1)` is reported
- **THEN** page 1 is re-fetched

#### Scenario: Rises during an in-flight refresh queue one trailing reload

- **GIVEN** a pull-to-refresh whose fetch is still in flight
- **WHEN** `onUnreadCount(1)` and then `onUnreadCount(2)` are reported, and then the in-flight fetch completes
- **THEN** no fetch starts while the refresh is in flight AND exactly one trailing `loadFirstPage()` runs after it completes AND its result is shown

#### Scenario: A queued reload is skipped when the settled load already holds the rows

- **GIVEN** a ViewModel whose construction load is still in flight, whose first report (0) was recorded, and whose next report (1) was queued
- **WHEN** the construction load settles holding 1 unread row
- **THEN** no trailing `loadFirstPage()` runs (one invocation in total)

#### Scenario: A rise during the initial load queues a trailing reload

- **GIVEN** a ViewModel whose construction load is still in flight and whose first report (0) was recorded
- **WHEN** `onUnreadCount(1)` is reported and the construction load then completes
- **THEN** one trailing `loadFirstPage()` runs (two invocations in total)

#### Scenario: A reload keeps a user in a later page in place

- **GIVEN** a list with two loaded pages of 20 rows, more on the server, and row 33 as the first visible row
- **WHEN** 1 new notification arrives and a qualifying count is reported
- **THEN** the list is replaced once, after the reload has read 3 pages AND it holds the new row and all 40 rows it had AND row 33 is still the first visible row AND `isRefreshing` was never true

#### Scenario: A reload stops although loaded rows have disappeared

- **GIVEN** a list with two loaded pages, a long history behind them, and a server that no longer returns the first and the last loaded row
- **WHEN** a qualifying count is reported
- **THEN** the reload stops at the first page that holds a row older than the last loaded one AND the two rows are gone from the list

#### Scenario: A reload of a short list costs one request

- **GIVEN** a complete list of 5 rows
- **WHEN** a qualifying count is reported
- **THEN** exactly one `loadFirstPage()` and no `loadMore(...)` call is made

#### Scenario: A failed reload keeps the rows and is tried again

- **GIVEN** a list with two loaded pages
- **WHEN** a qualifying count of 3 is reported and the reload fails, once on page 1 and once on page 2
- **THEN** each time the loaded rows stay on screen and no error state is shown AND the next report of 3 starts a new reload

#### Scenario: A failed reload of an empty list shows the error state

- **GIVEN** a list that loaded empty
- **WHEN** a qualifying count is reported and the reload fails
- **THEN** the error state with its retry is shown, not "Belum ada notifikasi"

#### Scenario: Paging goes on during and after a reload

- **GIVEN** a reload in flight
- **WHEN** the user scrolls to the end of the list, and separately a further page is still in flight or has failed when the reload lands
- **THEN** in the first case the next page is requested AND in the others it is requested once with the new cursor and no retry footer stays

#### Scenario: A row read during a reload stays read

- **GIVEN** a reload whose first page has returned a row as unread and whose second page is still in flight
- **WHEN** the user opens that row, its mark-read request succeeds, and the reload lands
- **THEN** the row is shown as read

### Requirement: The Notifikasi header stays readable at large text sizes

The title "Notifikasi" and the "mark all read" button SHALL share the shared 48 dp top bar at every system text size, the title at the start and the button at the end. The title SHALL be whole and on one line.

#### Scenario: The largest text size
- **WHEN** Notifikasi with at least one row is shown on a 360 dp wide screen at font scale 1.0 and 2.0
- **THEN** the title is one whole line both times AND the button is beside it, at the end of the same bar

### Requirement: A notification row shows its type, the actor and its age on a flat row

Each notification row SHALL render, per mockup frame 4:
- a leading 24 dp type icon in a 28 dp wide column, without a circle behind it (`painterResource(Res.drawable.*)`, decorative `contentDescription = null`), test-tagged `"$NOTIFICATION_TYPE_ICON_TAG:<kind>"`;
- **when the copy names the actor** (`post_liked`, `post_replied`, `followed` and `chat_message` with an actor identity), a first line with the actor's 30 dp `LetterAvatar` at the start and the time label at the end, and the type-keyed copy below it;
- **when it names nobody**, the copy and the time label on the first line;
- the excerpt below the copy, one line with an ellipsis;
- the **time label** in `rowSmall` / `onSurfaceVariant`: the compact relative age of `createdAt` per `mobile-design-system` § "Post and notification times render as relative ages" ("5 mnt" / "1 j" / "Kemarin" / "2 hr"), with `now` taken from the screen's injectable `Clock`;
- when unread, a background of `primary` at 7% over the surface. There is no dot; the "Baru" heading states the same in words.

The copy SHALL be `rowText` / `onSurface` for read and unread rows alike. The avatar is decorative and SHALL be hidden from screen readers. Its color comes from the actor's username, so the projected row SHALL carry `actorUsername` as a display string next to `actorName`, both null when the item names no actor. While a tapped row's by-id read is in flight, a progress circle SHALL take the place of its type icon, so nothing else in the row moves.

The icon is chosen by a pure `notificationIconKind(type)` carried on the projected row as `iconKind`. Colors come only from theme tokens:

| Kind | Types | Glyph | Color |
|---|---|---|---|
| `LIKE` | `post_liked` | `ic_post_like_filled` | `locationPin` |
| `REPLY` | `post_replied` | `ic_mode_comment` | `primary` |
| `FOLLOW` | `followed` | `ic_person_add_filled` | `onSurfaceVariant` |
| `CHAT` | `chat_message`, `chat_message_redacted` | `ic_chat_bubble` | `onTertiaryContainer` |
| `HIDDEN` | `post_auto_hidden` | `ic_visibility_off` | `onWarningContainer` |
| `MODERATION` | `account_action_applied` | `ic_block` | `onWarningContainer` |
| `PRIVACY` | `privacy_flip_warning` | `ic_privacy_shield` | `onWarningContainer` |
| `PREMIUM` | `subscription_billing_issue`, `subscription_expired` | `ic_workspace_premium` | `premiumBadge` |
| `GENERIC` | every other type, incl. unknown future values | `ic_nav_notifications_filled` | `onSurfaceVariant` |

#### Scenario: The projection maps each type family to its icon kind

- **WHEN** `notificationIconKind` is evaluated for `post_liked`, `post_replied`, `followed`, `chat_message_redacted`, `post_auto_hidden`, `subscription_expired`, and `some_future_type`
- **THEN** it returns `LIKE`, `REPLY`, `FOLLOW`, `CHAT`, `HIDDEN`, `PREMIUM`, and `GENERIC` respectively

#### Scenario: Each row renders its type icon

- **GIVEN** a loaded inbox with a `post_liked` row and a `followed` row
- **WHEN** the screen renders
- **THEN** a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:LIKE"` and a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:FOLLOW"` exist

#### Scenario: A row from the previous calendar day shows Kemarin

- **GIVEN** a row whose `created_at` is one day before the injected clock's `now`
- **WHEN** the screen renders
- **THEN** the row shows "Kemarin"

#### Scenario: The projection carries the row's created_at

- **WHEN** an item with `created_at = "2026-12-10T08:00:00Z"` is projected
- **THEN** its `NotificationRow.createdAt` is `"2026-12-10T08:00:00Z"`

#### Scenario: A recent row shows its age in minutes

- **GIVEN** a row whose `created_at` is 5 minutes before the injected clock's `now`
- **WHEN** the screen renders
- **THEN** the row shows "5 mnt" AND no clock time ("HH.mm") for that row

#### Scenario: The actor's avatar is shown only when the copy names the actor

- **GIVEN** a `post_liked` row with `actor_display_name = "Bob Builder"` and `actor_username = "bob_x"`, a `post_replied` row whose actor is masked, and a `post_auto_hidden` row with `actor_display_name = "Zed"`
- **WHEN** the screen renders
- **THEN** exactly one avatar is shown, with the initials "BB", AND the merged semantics of its row do not contain "BB" AND no row contains a UUID

#### Scenario: Unread rows have a tinted background

- **GIVEN** one unread and one read row
- **WHEN** the screen renders and the unread row is then marked read
- **THEN** only the unread row has the tinted background at first AND no row has it afterwards

#### Scenario: Resolving does not move the row

- **GIVEN** a tapped row whose by-id read is in flight
- **WHEN** the row renders
- **THEN** a progress circle stands where the type icon stood AND the row's copy and time keep their position

