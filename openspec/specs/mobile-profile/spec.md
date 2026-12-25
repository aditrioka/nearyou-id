# mobile-profile Specification

## Purpose
The `mobile-profile` capability is the `:mobile:app` profile surface — the keystone of the mobile critical path that turns the social-graph half of the product from a visible dead-end into a usable loop. It ships `ProfileScreen`, which renders a user's profile from the shipped `GET /api/v1/users/{user_id}` (`user-profile-read`) read, reachable both as the **self** profile in the Profil bottom-nav section and as an **other-user** root-stack overlay via the feed-card author-identity tap. The header shows identity, the follower, following and post counts, and a location and join-date row (mockup frame 3); below it the screen hosts the Postingan / Disukai post tabs (`mobile-profile-post-tabs`). It adds the app's **first follow/unfollow action** plus user-level **block** and **report**, and the self profile carries the "Edit Profil" entry into the display-name + bio editor (`profile-edit`). The profile re-reads on every resume and once after a settled follow change, so the counts and a private user's location stay current. It is a pure consumer of already-shipped backend endpoints (`user-profile-read`, `follow-system`, `user-blocking`, `reports`; the edit write lives in `profile-edit`) — no Flyway migration, no backend code — and it unblocks the live Following feed (which needs a follow action to be meaningful).
## Requirements
### Requirement: ProfileScreen renders a user's profile from the shipped profile read

The mobile app SHALL ship a composable `ProfileScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/profile/ProfileScreen.kt`, replacing `ProfilePlaceholderScreen.kt`) that renders a user's profile from `GET /api/v1/users/{user_id}` (`user-profile-read`) under `NearYouTheme` (light/dark).

**Header layout (mockup frame 3).** The header SHALL be, top to bottom, with 16 dp at the sides:

- **Avatar and actions:** the **letter avatar** (68 dp) on the left. On the right, at the height of the avatar's center, the actions of this profile: "Edit Profil" and the settings gear on the own profile, "Kirim pesan" and the follow toggle on another user's.
- **Name:** the **display name** (20 sp, extra bold), followed by the **Premium star** when `isPremium = true`. The star is the badge icon of the post rows with the content description `profile_premium_badge_icon_description` ("Akun Premium"); the word "Premium" is NOT shown. Below it the **`@username` handle**. The avatar derivation, the deterministic-color mapping and the @-handle `stringResource` format reuse `mobile-post-card`, so the identity treatment cannot drift.
- **Bio**, when non-null. It is omitted with no empty row when null.
- **Location and join date row:** a `location_on` icon tinted with the `locationPin` color, then `locationCity` when non-null, then a `·` separator, then "Gabung {bulan} {tahun}" formatted from `joinedAt` in the device time zone with Indonesian month abbreviations (Jan, Feb, Mar, Apr, Mei, Jun, Jul, Agu, Sep, Okt, Nov, Des).
  - When `locationCity` is null, the icon, the city and the separator SHALL be omitted, and only the join date renders.
  - When `joinedAt` is absent or unparseable, the join part SHALL be omitted.
- **Counts:** one line of text pairs, each a bold count followed by its `stringResource` label, in this order: **Postingan** (`postCount`, not tappable), **Mengikuti** and **Pengikut** (tappable, per § "Follower and following counts are tappable entries to the member lists"). Counts render with the Indonesian `.` thousands separator (`1204` → "1.204").

**The name shows once.** The app name, the logo and the word "Profil" SHALL NOT be shown as a title on a profile, and the display name SHALL NOT be on the screen twice:

- On the **own profile** the header starts at the top of the section, with no bar above it. When the display name has been scrolled out of view, a 48 dp `NearYouTopBar` (`mobile-design-system`) with the display name as its title SHALL appear over the list; it SHALL go when the name is in view again. While no header is shown (loading, not found, failed), a `NearYouTopBar` with only the settings gear SHALL be shown, so Settings stays reachable.
- On **another user's profile** a `NearYouTopBar` with a back arrow (`cta_back`, icon only) SHALL stay at the top. It SHALL have no title until the display name has been scrolled out of view, and the display name from then on.

No hardcoded UI string literals SHALL appear in the screen source.

**Self and other-user use.** The screen SHALL be usable for both:

- the **self** read, rendered in the shell's Profil section: inset-free, with no own `Scaffold`/`TopAppBar`;
- an **other-user** read: a root-stack overlay owning its own top bar.

It is the same composable, parameterized by the resolved profile and the endpoint's `isSelf`. The post tabs below the header are specified by `mobile-profile-post-tabs`.

**Out of scope.** The frame's Premium tenure chip and tier-coloured name shimmer are NOT part of this requirement (Premium tenure is deferred by the 2026-12-03 scope cut).

#### Scenario: Profile renders identity, bio, and counts

- **GIVEN** a loaded profile with `displayName = "Raka Pratama"`, `username = "raka.jkt"`, `bio = "Penyuka kopi"`, `postCount = 1204`, `followerCount = 12`, `followingCount = 34`
- **WHEN** `ProfileScreen` is rendered
- **THEN** the tree contains "Raka Pratama", the handle format applied to "raka.jkt" (rendering "@raka.jkt"), "Penyuka kopi", the post count "1.204" with the "Postingan" label, and the follower/following count numbers 12 and 34

#### Scenario: Null bio renders no bio row

- **GIVEN** a loaded profile whose `bio` is null (absent on the wire)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no empty bio row is rendered (no blank text node, no crash)

#### Scenario: Premium badge reflects isPremium

- **WHEN** `ProfileScreen` is rendered with `isPremium = true` and again with `isPremium = false`
- **THEN** the Premium star with the content description "Akun Premium" is present in the first render and absent in the second, AND no node shows the text "Premium" in either

#### Scenario: Location and join date render from the profile read

- **GIVEN** a loaded profile with `locationCity = "Jakarta Selatan"` and `joinedAt = "2026-02-14T03:00:00Z"`, rendered in the `Asia/Jakarta` time zone
- **WHEN** `ProfileScreen` is rendered
- **THEN** the tree contains "Jakarta Selatan" AND "Gabung Feb 2026"

#### Scenario: A null location renders only the join date

- **GIVEN** a loaded profile with no `locationCity`
- **WHEN** `ProfileScreen` is rendered
- **THEN** the join date renders AND no location icon, city or separator is rendered

#### Scenario: The counts stand in one line in the approved order

- **WHEN** a profile is rendered at font scale 1.0 on a screen 360 dp wide
- **THEN** the three counts and their labels share one line AND read "Postingan", "Mengikuti", "Pengikut" from left to right

#### Scenario: The own name moves into the bar only after scrolling

- **GIVEN** the own profile "Raka Pratama" with enough posts to scroll
- **WHEN** the list is at the top, then is scrolled until the display name is out of view, then is scrolled back
- **THEN** exactly one node with "Raka Pratama" as a header or a title is shown each time: in the header, then in the top bar, then in the header again

#### Scenario: Another user's bar has no title at the top

- **GIVEN** another user's profile with enough posts to scroll
- **WHEN** the list is at the top, and then is scrolled until the display name is out of view
- **THEN** the bar shows the back arrow and the kebab without a title at first, AND the display name as its title afterwards

#### Scenario: Settings stays reachable when the own profile does not load

- **GIVEN** the own profile read answers `NetworkError`
- **WHEN** the Profil section is shown
- **THEN** the settings gear is present and opens Settings AND the failed state with its retry button is shown

### Requirement: ProfileApiClient parses the SHIPPED camelCase profile wire with null tolerance

`ProfileApiClient` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/profile/`) SHALL issue `GET /api/v1/users/{user_id}` and parse a `@Serializable UserProfileResponse` whose field names match the SHIPPED backend serialization in `backend/ktor/.../user/` (`user-profile-read`), NOT a stale spec JSON example.

**DTO fields.** The DTO SHALL be **camelCase**:

- `userId: String`, `username: String`, `displayName: String`, `bio: String? = null`;
- `followerCount: Int`, `followingCount: Int`, `postCount: Int = 0`;
- `joinedAt: String? = null`, `locationCity: String? = null`;
- `isSelf: Boolean`, `followedByViewer: Boolean`, `isPremium: Boolean`;
- `isPrivate: Boolean? = null`, `usernameLastChangedAt: String? = null`.

**Null tolerance.** `bio`, `locationCity`, `isPrivate` and `usernameLastChangedAt` MUST be nullable-with-default, because the app-wide `Json { explicitNulls = false }` OMITS them from the JSON when null: an absent key MUST decode to `null`, not throw. `postCount` and `joinedAt` are defaulted so a response from a backend that predates `profile-post-tabs` still decodes.

**Domain mapping.** The repository maps:

- `postCount`, `joinedAt` and `locationCity` onto the domain `UserProfile`;
- `usernameLastChangedAt` to the domain `UserProfile.usernameLastChangedAt: Instant?`, fail-soft: an unparseable value maps to `null` (never a failed read), since the field only drives advisory UI and the server stays authoritative.

**Transport.**

- The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin; this capability MUST NOT reimplement token attachment.
- No `X-Session-Id` header (the profile read is not per-session soft-capped).
- `CancellationException` MUST be rethrown, never mapped to a failure.

#### Scenario: Parses the shipped camelCase wire with bio present and isPrivate omitted

- **GIVEN** a MockEngine returning `200` with `{ "userId": "...", "username": "raka.jkt", "displayName": "Raka Pratama", "bio": "halo", "followerCount": 3, "followingCount": 5, "postCount": 7, "joinedAt": "2026-02-14T03:00:00Z", "locationCity": "Bandung", "isSelf": false, "followedByViewer": true, "isPremium": false }` (no `isPrivate` key)
- **WHEN** the body is parsed
- **THEN** parsing succeeds AND `bio = "halo"`, `postCount = 7`, `joinedAt = "2026-02-14T03:00:00Z"`, `locationCity = "Bandung"`, `followedByViewer = true`, AND `isPrivate` decodes to `null` (absent tolerated)

#### Scenario: Omitted bio decodes to null

- **GIVEN** a `200` body with no `bio` key and all required fields present
- **WHEN** the body is parsed
- **THEN** parsing succeeds with `bio = null` (no `SerializationException`)

#### Scenario: Omitted header fields decode to their defaults

- **GIVEN** a `200` body with no `postCount`, `joinedAt` or `locationCity` key
- **WHEN** the body is parsed
- **THEN** parsing succeeds with `postCount = 0`, `joinedAt = null` and `locationCity = null`

#### Scenario: The self-only last-changed time maps to an Instant, absent or malformed to null

- **GIVEN** a self-read `200` body carrying `"usernameLastChangedAt": "2026-10-01T08:00:00Z"`, and separately one without the key, and separately one carrying `"usernameLastChangedAt": "not-a-date"`
- **WHEN** the repository loads each profile
- **THEN** each is `ProfileOutcome.Loaded` AND `usernameLastChangedAt` is `Instant.parse("2026-10-01T08:00:00Z")`, `null`, and `null` respectively

#### Scenario: snake_case body does not bind (negative guard)

- **GIVEN** a `200` body using snake_case `user_id` / `display_name` / `follower_count` (a stale-spec JSON shape, NOT the shipped wire)
- **WHEN** the body is parsed into `UserProfileResponse`
- **THEN** the camelCase fields are NOT populated from the snake_case keys (the casing-drift trap is guarded, per the PR #128 precedent)

### Requirement: The profile read maps to a sealed ProfileOutcome with a constant not-found

`ProfileRepository` (behind a `ProfileFlow` seam) SHALL map the profile read to a sealed `ProfileOutcome`: `Loaded(profile)` (200), `NotFound` (404 `user_not_found`), and `NetworkError` (5xx / transport / parse failure). The `404 user_not_found` body is **constant and byte-identical** across unknown / shadow-banned / soft-deleted / blocked-either-direction targets (`user-profile-read` § leak-safety) — the repository MUST map all of them to the SINGLE `NotFound` member and MUST NOT attempt to distinguish the cause. The mapping SHALL have no generic `else`/wildcard branch; `401` is delegated to the `Auth` plugin; `CancellationException` is rethrown. A malformed-UUID `400 invalid_request` is unreachable from the UI (the screen only navigates to ids it received from the wire) but, if returned, maps to `NetworkError` (a non-actionable failure), NOT a separate state.

#### Scenario: 404 maps to the single NotFound outcome regardless of cause

- **GIVEN** a MockEngine returning `404` with `{ "error": { "code": "user_not_found" } }`
- **WHEN** `loadProfile(userId)` runs
- **THEN** the outcome is `ProfileOutcome.NotFound` (the same member for every 404 cause — no direction hint, no per-cause branch)

#### Scenario: 5xx and transport failures map to NetworkError

- **WHEN** the read returns `503`, and again when the transport throws an `IOException`
- **THEN** both map to `ProfileOutcome.NetworkError` AND a thrown `CancellationException` is rethrown, NOT mapped to `NetworkError`

### Requirement: Self vs other-user rendering is driven by isSelf

`ProfileScreen` SHALL show the follow/unfollow toggle, the **"Kirim pesan"** action, and the kebab (Blokir / Laporkan), which stands at the end of the top bar, **only when `isSelf = false`**. The kebab SHALL be shown only once the profile has loaded, because its entries name the user. When `isSelf = true` (the self read) it SHALL render NO follow toggle, NO "Kirim pesan" action, and NO block/report kebab for the profile itself (a user cannot follow, message, block, or report themselves; the backend rejects self-follow/self-DM/self-block/self-report anyway). These rules govern the **profile header and its top bar** only. The post cards in the profile's lists carry their own per-post kebab (`mobile-profile-post-tabs`): on the self "Disukai" tab, another author's card offers Laporkan / Blokir against that author, never against the profile owner. The self profile is reached via the Profil bottom-nav section (its `userId` resolved from the session, per `mobile-home-tab-host`); an other-user profile is reached via `ProfileRoute(userId)`.

#### Scenario: Self read shows no actions

- **GIVEN** a loaded profile with `isSelf = true`
- **WHEN** `ProfileScreen` is rendered
- **THEN** no follow/unfollow control, no "Kirim pesan" action, and no Blokir/Laporkan kebab for the profile are present in the tree

#### Scenario: Other-user read shows the actions

- **GIVEN** a loaded profile with `isSelf = false`
- **WHEN** `ProfileScreen` is rendered
- **THEN** a follow/unfollow control AND a "Kirim pesan" action AND a kebab exposing Blokir + Laporkan are present

### Requirement: ProfileRoute is a serializable NavKey carrying only the userId resource key

The change SHALL introduce a `ProfileRoute` `NavKey` (in `screens/routing/NavKeys.kt`) carrying exactly `userId: String` — the resource key the keyed read requires. It SHALL be `@Serializable` AND registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (so the back stack is saveable on Kotlin/Native per `mobile-app-scaffold`). `ProfileRoute` MUST NOT declare any `latitude`/`longitude` (or other raw-coordinate) property and MUST NOT carry any token. The `userId` SHALL NOT be rendered as a UI string anywhere on the screen (it is used only as the API path param). `ProfileRoute` is mapped to `ProfileScreen` (other-user mode) in `appEntryProvider` and pushed onto the **root** back stack by `mobile-home-tab-host`.

#### Scenario: ProfileRoute declares userId only, no coordinates or token

- **WHEN** inspecting the `ProfileRoute` declaration
- **THEN** it declares `userId` AND declares NO `latitude`/`longitude` (or any raw-coordinate) property AND no token property

#### Scenario: ProfileRoute round-trips through the polymorphic serializer

- **GIVEN** a `ProfileRoute("11111111-1111-1111-1111-111111111111")`
- **WHEN** it is serialized + deserialized via the `navSavedStateConfiguration` polymorphic `SerializersModule` (the iOS saved-state path)
- **THEN** decoding succeeds and yields an equal `ProfileRoute`, with no `SerializationException`

#### Scenario: The userId is not rendered

- **GIVEN** an other-user profile reached via `ProfileRoute("11111111-1111-1111-1111-111111111111")`
- **WHEN** the screen is rendered
- **THEN** no UI node contains the userId UUID string (only the display identity is shown)

### Requirement: Follow toggle is optimistic, seeded by followedByViewer, status-driven

The follow control's initial state SHALL be the profile read's `followedByViewer`. A tap SHALL flip the state optimistically and issue `POST /api/v1/follows/{user_id}` (follow) or `DELETE /api/v1/follows/{user_id}` (unfollow). The `DELETE` returns `204` idempotently (a no-op when no edge exists, never `404`). The `POST` returns `204` on success OR — unlike the `DELETE` — a **constant `404 user_not_found`** when the target is unresolvable (unknown / soft-deleted / shadow-banned / blocked-either-direction; per `follow-system` § "Follow target user must exist", which resolves the target through the same visibility gate as the profile read and answers the byte-identical constant 404). The repository SHALL map results to `FollowToggleOutcome` (`Followed` / `Unfollowed` / `RateLimited(retryAfterSeconds)` / `TargetGone` (the follow-`POST` constant 404) / `NetworkError`), preserving `Retry-After` for `429`. On a non-204 result the optimistic flip SHALL revert; a `429` SHALL revert AND surface the follow-churn rate-limit message (`stringResource`); a `TargetGone` SHALL revert AND surface a neutral, direction-less "user unavailable" message (`stringResource`) — the constant 404 carries no cause, so the message MUST NOT hint at a block/shadow-ban/deletion — with NO forced navigation. The displayed `followerCount` SHALL NOT be mutated locally on toggle (it is a read snapshot of a raw public aggregate). The follow control is never shown on the self read.

#### Scenario: Follow flips optimistically and persists on 204

- **GIVEN** an other-user profile with `followedByViewer = false`
- **WHEN** the follow control is tapped and the `POST` returns `204`
- **THEN** the control immediately shows the followed state AND remains followed after the outcome resolves AND `followerCount` is unchanged locally

#### Scenario: Failure reverts the optimistic flip

- **GIVEN** an other-user profile with `followedByViewer = false`
- **WHEN** the follow control is tapped and the `POST` returns `503` (or the transport fails)
- **THEN** the control reverts to the not-followed state

#### Scenario: 429 reverts and surfaces the churn limit

- **WHEN** the follow `POST` returns `429` with a `Retry-After`
- **THEN** the optimistic flip reverts AND a follow-churn rate-limit message (sourced via `stringResource`) is surfaced

#### Scenario: Follow POST on a now-unresolvable target maps to TargetGone and reverts

- **GIVEN** an other-user profile with `followedByViewer = false`
- **WHEN** the follow control is tapped and the `POST /api/v1/follows/{id}` returns the constant `404 user_not_found` (the target was shadow-banned / blocked / soft-deleted since the read)
- **THEN** the outcome is `FollowToggleOutcome.TargetGone` AND the optimistic flip reverts AND a neutral "user unavailable" message (sourced via `stringResource`, with no block/shadow-ban/deletion hint) is surfaced AND the screen does NOT force-navigate

### Requirement: Block confirms, calls the block endpoint, then pops back

The other-user kebab SHALL expose "Blokir @{username}" which opens a confirmation modal (`docs/03-UX-Design.md` § Block User UX): the prompt copy via `stringResource`, a red "Blokir" confirm and a "Batal" dismiss. Confirming SHALL issue `POST /api/v1/blocks/{user_id}`; the repository maps results to `BlockOutcome` (`Blocked` / `RateLimited(retryAfterSeconds)` / `NetworkError`). On `Blocked` (204) the screen SHALL surface the success toast (`stringResource`) and **pop back** (the just-blocked profile would `404` on any re-read and the backend has removed follows in both directions) — modeled as a nullable one-shot state field consumed via an `onXxxShown()` callback, NOT a `Channel`/`SharedFlow`. A `429` SHALL surface the block rate-limit message and NOT pop. Block is impossible on the self read (no kebab).

#### Scenario: Confirming a block calls the endpoint and pops back

- **GIVEN** an other-user profile, the kebab open, "Blokir" tapped, the confirmation modal shown
- **WHEN** the modal's red "Blokir" is confirmed and the `POST /api/v1/blocks/{id}` returns `204`
- **THEN** a success toast is surfaced AND a one-shot "navigate back" state is emitted (consumed via its `onXxxShown()` callback), popping the overlay

#### Scenario: Cancelling the modal makes no network call

- **GIVEN** the block confirmation modal shown
- **WHEN** "Batal" is tapped
- **THEN** no `POST /api/v1/blocks` request is issued AND the screen stays on the profile

### Requirement: Report opens a 6-category reason picker mapped to the wire enum

The other-user kebab SHALL expose "Laporkan" which opens a reason picker showing the six `docs/03-UX-Design.md` § Report UX categories — Spam / Ujaran kebencian (SARA) / Pelecehan / Konten dewasa / Misinformasi / Lainnya (each a `:shared:resources` string) — plus an optional note field of ≤200 Unicode code points (the submit disabled past 200 cp, matching the server bound; the note is omitted from the body when blank). Submitting SHALL issue `POST /api/v1/reports` with body `{ "target_type": "user", "target_id": "<userId>", "reason_category": "<mapped>", "reason_note"?: "<note>" }` (snake_case wire). A pure, exhaustively-tested commonMain mapping SHALL map each picker category to its wire `reason_category` value: Spam→`spam`, Ujaran kebencian (SARA)→`hate_speech_sara`, Pelecehan→`harassment`, Konten dewasa→`adult_content`, Misinformasi→`misinformation`, Lainnya→`other`. The wire values `self_harm` and `csam_suspected` are internal/automated classifications and MUST NOT appear in the picker. The repository maps results to `ReportOutcome` (`Submitted` (204) / `Duplicate` (409 `duplicate_report` — matching the shipped `ReportRoutes.kt` and the `reports` spec, whose purpose line was reconciled from the stale `reports.duplicate` to `duplicate_report` in the 2026-06-13 triage sweep) / `RateLimited(retryAfterSeconds)` (429) / `NetworkError`). `Submitted` surfaces the success toast; `Duplicate` surfaces an "already reported" message; `429` surfaces the report rate-limit message.

#### Scenario: Report submits with the mapped wire enum

- **GIVEN** an other-user profile, the reason picker open, "Pelecehan" selected, a 10-character note entered
- **WHEN** submit is tapped and the `POST /api/v1/reports` returns `204`
- **THEN** the request body has `target_type = "user"`, `target_id = <the profile's userId>`, `reason_category = "harassment"`, `reason_note = <the note>` AND a success toast is surfaced

#### Scenario: Picker exposes exactly the six user-facing categories

- **WHEN** the reason picker is inspected
- **THEN** it contains exactly the six categories (Spam / Ujaran kebencian (SARA) / Pelecehan / Konten dewasa / Misinformasi / Lainnya) AND no `self_harm` / `csam_suspected` option

#### Scenario: Duplicate report surfaces the already-reported message

- **WHEN** the `POST /api/v1/reports` returns `409` with `{ "error": { "code": "duplicate_report" } }`
- **THEN** the outcome is `ReportOutcome.Duplicate` AND an "already reported" message (sourced via `stringResource`) is surfaced (no crash, no generic error)

#### Scenario: Report note is gated at 200 Unicode code points

- **WHEN** the note field holds exactly 200 Unicode code points (including a surrogate-pair emoji), and again at 201
- **THEN** submit is enabled at 200 and disabled at 201, AND the gate counts **Unicode code points** (NOT the UTF-16 `.length`, so a regression to `.length` would fail the test) — matching the server's ≤200 bound

#### Scenario: Blank note is omitted from the request body

- **WHEN** a report is submitted with an empty/blank note
- **THEN** the `POST /api/v1/reports` body contains NO `reason_note` key (the field is omitted, not sent as `""` or `null`)

### Requirement: A pure Compose-free ProfileUiState projection

The mobile app SHALL model the screen state as a Compose-free `ProfileUiState` (a `data class` or sealed type) produced by a pure projection function mapping the `ProfileOutcome` (+ an `isInitialLoad` flag and the live follow/block/report sub-states) to the rendered state — mirroring `NearbyTimelineUiState` / `PostDetailUiState` — so the mapping is deterministically unit-testable in commonTest without composing UI. Initial-load vs refresh SHALL be separate fields (per `mobile-design-system`): `isInitialLoad = true` with no content maps to a loading state; a `NotFound` outcome maps to a not-found state; a `NetworkError` (with no prior content) maps to an error state with a retry control. The one-shot events (block→navigate-back, the toasts, the `429`/duplicate banners) SHALL be nullable fields cleared via `onXxxShown()` callbacks. The projection MUST carry no PII (no userId, no coordinates) beyond the display fields rendered.

#### Scenario: Initial load maps to loading; not-found maps to not-found

- **WHEN** the projection runs with `isInitialLoad = true` and no outcome, and again with a `NotFound` outcome
- **THEN** the first yields a loading state AND the second yields a not-found state (a single not-found state, no per-cause variation)

#### Scenario: One-shot events are nullable state fields, not streams

- **WHEN** inspecting the `ProfileViewModel` + `ProfileUiState`
- **THEN** the navigate-back / toast / banner one-shots are nullable `ProfileUiState` fields consumed via `onXxxShown()` callbacks AND no `Channel`/`SharedFlow` ViewModel→UI event bus is introduced

### Requirement: Profile rendering carries no PII and does not log bodies

`ProfileScreen` and its data layer SHALL render only display fields: the display name, @handle, bio, the counts (including the post count), the Premium badge, the header city (`locationCity`), the join month and year ("Gabung {bulan} {tahun}", formatted from `joinedAt`; the raw instant is never shown), and the post cards of the profile lists, whose fields are governed by `mobile-profile-post-tabs`. The target `userId` and the listed posts' ids and author ids (UUIDs) MUST NOT be rendered in any UI node. No raw coordinates exist on this surface: the profile lists carry none. Tokens and response bodies MUST NOT be logged (`HttpClientFactory` stays at `LogLevel.HEADERS` with `Authorization` sanitization; this capability MUST NOT widen logging).

#### Scenario: The userId UUID is not in the rendered tree and not logged

- **GIVEN** a profile reached via `ProfileRoute("11111111-1111-1111-1111-111111111111")` with `username = "raka.jkt"`
- **WHEN** the screen is rendered
- **THEN** no UI node contains the UUID `11111111-1111-1111-1111-111111111111` (the display identity is shown) AND `HttpClientFactory` remains at `LogLevel.HEADERS` (bodies not logged)

#### Scenario: The header and the post list render display fields only

- **GIVEN** that profile with `joinedAt = "2026-02-14T03:00:00Z"`, `locationCity = "Jakarta Selatan"`, and one listed post whose `id` is a UUID and whose `author_user_id` is the profile's UUID
- **WHEN** the screen is rendered
- **THEN** the header shows "Jakarta Selatan" and "Gabung Feb 2026" AND no UI node contains either UUID or the raw `2026-02-14T` instant

### Requirement: All profile copy is sourced via shared resources

Every user-facing string on the profile surface (the counts labels, the description of the Premium star, the follow/unfollow labels, the kebab items, the block confirmation modal copy, the report categories + note placeholder, the toasts, the not-found / error / loading copy) SHALL be sourced via `:shared:resources` `stringResource(Res.string.<name>)` in single-language Bahasa Indonesia. No hardcoded UI string literal SHALL appear in the profile source. Each new key SHALL be covered by `SharedStringsCatalogTest`, which parses the declared keys from `strings.xml` and asserts they match the generated `Res.allStringResources` key set 1:1 (no per-change list or count edit).

#### Scenario: No hardcoded UI strings on the profile surface

- **WHEN** the `screens/profile/` + `profile/` sources are inspected
- **THEN** no hardcoded UI string literal appears AND every user-facing string resolves from a `Res.string` accessor AND `SharedStringsCatalogTest` passes (each new key is declared in `strings.xml` with a generated `Res.string` accessor)

### Requirement: Profile Koin wiring reuses the shared client

`ProfileApiClient` and `ProfileRepository` SHALL be registered as Koin singletons in `di/MobileModule.kt`, with `single<ProfileFlow> { get<ProfileRepository>() }`, reusing the shared `HttpClient` (no new client, no `X-Session-Id`). `ProfileViewModel` SHALL be obtained via `koinViewModel()` scoped to the Nav3 entry and SHALL talk to `ProfileFlow`, never to the ApiClient directly (the `UI → ViewModel → Repository → ApiClient` dependency direction).

#### Scenario: ViewModel depends on the repository seam, not the ApiClient

- **WHEN** inspecting `ProfileViewModel` and `di/MobileModule.kt`
- **THEN** `ProfileViewModel` depends on `ProfileFlow` (bound to `ProfileRepository`) and holds no `ProfileApiClient` reference AND the repository + client are Koin singletons reusing the shared `HttpClient`

### Requirement: Profile test trio

The change SHALL ship: (1) **commonTest** covering the `ProfileUiState` projection (loading / loaded-self / loaded-other / not-found / error), the follow optimistic-flip + revert-on-failure + 429-revert, the block→navigate-back one-shot, the report category→wire-enum mapping (all six) + duplicate (409) + 429, the `UserProfileResponse` parse against the shipped camelCase wire (incl. omitted-`bio` and omitted-`isPrivate` fixtures) + the snake_case negative guard, the constant-404→`NotFound` mapping, the no-generic-fallthrough in each outcome mapping, the `CancellationException`-rethrow, and the `ProfileRoute` polymorphic serialized round-trip — via `FakeProfileFlow` + MockEngine + `runTest`; (2) a **Robolectric** `ProfileScreenTest` (`mobile/app/src/androidUnitTest/...`, added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list per the `*ScreenTest` convention) covering self vs other rendering, the follow control presence/absence on self, the block confirmation modal (incl. Batal makes no call), the report reason picker (exactly six categories), counts not tappable, and the no-UUID-in-tree assertion; (3) an **iosTest** flow test (`mobile/app/src/iosTest/...`, mirroring `NearbyTimelineFlowIosTest` / the post-detail iOS test, Kotlin/Native-legal function names) exercising the profile surface on the simulator.

#### Scenario: The three test layers exist and pass

- **WHEN** the test suite is run
- **THEN** the commonTest projection/parse/mapping tests, the Robolectric `ProfileScreenTest`, and the iosTest flow test all exist and pass, AND `ProfileScreenTest` is in the Release-variant exclude block so `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: Follower and following counts are tappable entries to the member lists

`ProfileScreen` SHALL render `followerCount` and `followingCount` as numbers with a `stringResource` label, and each count SHALL be a **tappable control** that navigates to the follower/following member-list surface (`mobile-follow-lists`) opened at the matching tab: tapping the **follower** count emits navigation to `FollowListRoute(userId, initialTab = Followers)` and tapping the **following** count emits navigation to `FollowListRoute(userId, initialTab = Following)`. Each count control SHALL say what a tap does through a `stringResource` click label and SHALL carry no content description, because that would keep a screen reader from saying the count itself. It SHALL have a touch target at least 48 dp high. The tappable counts apply to **both** the self read and the other-user read (a user may browse their own and others' follower/following lists; the backend filters each list against the viewer regardless of owner). The displayed count VALUES remain a read snapshot of the raw public aggregate and SHALL NOT be mutated locally (unchanged from the prior behavior — a follow/unfollow elsewhere does not adjust the number here). The `userId` passed to `FollowListRoute` is the profile's resolved id (the same id the profile read used) and SHALL NOT be rendered as a UI string. The navigation SHALL be emitted to the host (the `mobile-home-tab-host` root-stack push mechanism), not performed by `ProfileScreen` directly.

#### Scenario: Counts are tappable and navigate to the matching list tab

- **WHEN** the follower count is activated, and again when the following count is activated
- **THEN** the follower-count activation emits navigation to `FollowListRoute(userId, initialTab = Followers)` AND the following-count activation emits navigation to `FollowListRoute(userId, initialTab = Following)` AND each count is a clickable node in the semantics tree carrying its number, its label and a `stringResource` click label, AND no content description

#### Scenario: Tapping a count does not mutate the displayed value

- **GIVEN** a loaded profile with `followerCount = 12` and `followingCount = 34`
- **WHEN** either count is activated
- **THEN** the rendered count values remain 12 and 34 (only a navigation intent is emitted; no local count mutation)

#### Scenario: Both self and other-user reads expose the tappable counts

- **WHEN** `ProfileScreen` is rendered with `isSelf = true` and again with `isSelf = false`
- **THEN** in both renders the follower and following counts are tappable controls wired to `FollowListRoute` with the profile's `userId` (the counts entry is independent of the follow/block/report actions, which remain `isSelf = false` only)

### Requirement: "Kirim pesan" opens or resumes a 1:1 conversation from the other-user profile

The other-user `ProfileScreen` SHALL render a "Kirim pesan" action beside the follow toggle: an outlined round button of 36 dp with the send icon, whose content description is `profile_send_message` ("Kirim pesan") and whose touch target is at least 48 dp. The actions SHALL wrap below the avatar rather than shrink or be cut when they outgrow the width (e.g. at a large font scale). Activating it SHALL make `ProfileViewModel` call the shipped create-or-return path through the `ChatFlow` seam (`ChatFlow.createOrReturn(recipientUserId)` with the profile's resolved `userId`; never `ConversationsApiClient` directly, per the `UI → ViewModel → Repository → ApiClient` direction) and map the `CreateConversationOutcome` exhaustively (no generic fallthrough):

- `Ready(conversationId)` (the endpoint's `201` new OR `200` existing) SHALL set a nullable one-shot `ProfileUiState.openChat`. It carries the conversation id plus the partner's display identity (`username`, `displayName`, and the `isPremium` badge flag), snapshotted from the loaded profile when the call resolves, so consuming it never depends on the current phase. The screen SHALL consume it by emitting `onOpenChatThread(conversationId, partnerUsername, partnerDisplayName, partnerIsPremium)` to the host (the same name and shape as the shell's existing thread-push lambda) and then SHALL clear it via `onChatOpened()`. The host (`AppEntryProvider`) SHALL push `ChatThreadRoute(conversationId, partnerUsername, partnerDisplayName, partnerIsPremium)` onto the root back stack. `ProfileScreen` performs no navigation itself. A `Ready` that resolves after a block from the same profile has already succeeded (the block navigate-back is pending) SHALL NOT open the chat; the block wins.
- `Blocked` (`403`) SHALL surface the docs-verbatim `chat_send_blocked` copy ("Tidak dapat mengirim pesan ke user ini") and SHALL NOT navigate.
- `RecipientNotFound` (`404`) SHALL surface the existing neutral, direction-less "user unavailable" copy (`profile_action_user_unavailable`), with no block/shadow-ban/deletion hint, and SHALL NOT navigate.
- `SelfConversation`, `Error`, `NetworkError`, and `SessionExpired` SHALL surface the generic `profile_action_failed` copy and SHALL NOT navigate. A terminal `401` is additionally re-routed by the `Auth` plugin.

Messages SHALL use the existing nullable `ProfileUiState.message` one-shot (no `Channel`/`SharedFlow`). While a create-or-return is in flight (`ProfileUiState.isOpeningChat = true`), the action SHALL be disabled and a further activation SHALL NOT issue a second call. The call is also a no-op on the self read or before the profile has loaded. The `ChatThreadRoute` pushed SHALL carry only the conversation id + display identity (no user UUID, per `mobile-chat` § "Chat navigation uses serializable root-stack routes with no PII"), and the target `userId` SHALL NOT be rendered or logged.

`ProfileScreen` SHALL resolve `ChatFlow` fail-safe (`getKoin().getOrNull<ChatFlow>()`, the established `TimelineAds` / `SettingsScreen` idiom). Production always binds `ChatFlow` (`di/MobileModule.kt`). When it is unbound, the "Kirim pesan" action SHALL be absent rather than the screen failing to resolve.

#### Scenario: Ready opens the thread with the profile's display identity

- **GIVEN** an other-user Premium profile (`username = "raka.jkt"`, `displayName = "Raka Pratama"`, `isPremium = true`) and a create-or-return that yields `Ready("c1")`
- **WHEN** "Kirim pesan" is activated
- **THEN** `ChatFlow.createOrReturn` is called once with the profile's resolved `userId` AND `onOpenChatThread("c1", "raka.jkt", "Raka Pratama", true)` is emitted to the host AND the `openChat` one-shot is cleared after emission (a second activation that resolves the same `"c1"` emits again)

#### Scenario: Existing and new conversations behave identically

- **WHEN** the create-or-return resolves an existing conversation (`200`) and, separately, a new one (`201`)
- **THEN** both collapse to `Ready(conversationId)` AND both open the thread the same way (no user-visible difference)

#### Scenario: Blocked surfaces the send-blocked copy and does not navigate

- **WHEN** the create-or-return yields `Blocked`
- **THEN** the message one-shot is the `chat_send_blocked` copy AND no `onOpenChatThread` is emitted

#### Scenario: Recipient not found surfaces the neutral unavailable copy

- **WHEN** the create-or-return yields `RecipientNotFound`
- **THEN** the message one-shot is the neutral `profile_action_user_unavailable` copy (no block/shadow-ban/deletion hint) AND no `onOpenChatThread` is emitted

#### Scenario: Other failures surface the generic failure copy

- **WHEN** the create-or-return yields `SelfConversation`, `Error`, `NetworkError`, or `SessionExpired`
- **THEN** each maps to the `profile_action_failed` message AND no `onOpenChatThread` is emitted AND `isOpeningChat` returns to false

#### Scenario: In-flight guard prevents a double push

- **GIVEN** a create-or-return that has not yet resolved
- **WHEN** "Kirim pesan" is activated a second time
- **THEN** `ChatFlow.createOrReturn` has been called exactly once AND the action renders disabled while in flight

#### Scenario: A Ready after a successful block does not open the chat

- **GIVEN** a create-or-return that has not yet resolved
- **WHEN** a block from the same profile succeeds (navigate-back pending) AND the create-or-return then resolves `Ready`
- **THEN** no `openChat` one-shot is set (the block's navigate-back wins) AND `isOpeningChat` returns to false

#### Scenario: A not-yet-loaded profile never calls create-or-return

- **GIVEN** a profile that is not loaded (`NotFound` / `NetworkError`)
- **WHEN** the ViewModel's send-message entry is invoked
- **THEN** `ChatFlow.createOrReturn` is NOT called

#### Scenario: Self read never calls create-or-return

- **GIVEN** a loaded self profile (`isSelf = true`)
- **WHEN** the ViewModel's send-message entry is invoked
- **THEN** `ChatFlow.createOrReturn` is NOT called

#### Scenario: Action is absent when ChatFlow is unbound

- **GIVEN** a Koin graph with no `ChatFlow` binding
- **WHEN** an other-user `ProfileScreen` renders
- **THEN** the screen renders normally (identity, follow toggle, kebab) AND no "Kirim pesan" action is present

### Requirement: The profile re-reads on resume

`ProfileScreen` SHALL re-read its profile on every `ON_RESUME` (a `LifecycleEventEffect(Lifecycle.Event.ON_RESUME)` calling `ProfileViewModel.onResume()`, which bumps the read-only `resumeEpoch: StateFlow<Int>` the profile post lists key their resume refresh on (`mobile-profile-post-tabs`) and then calls `refresh()`), so a return from another surface shows fresh data — e.g. back from Settings after a username change (`mobile-premium-username` § "A successful change shows the success toast and returns to Settings"), a section switch, or a foreground return. The re-read SHALL use the same `ProfileFlow.loadProfile(userId)` as the initial load (no cache, no new endpoint), SHALL be silent (the current phase stays mounted; no Loading flash), and SHALL obey these rules:

- **Initial load** — a refresh while the initial load is in flight SHALL be a no-op (the first resume lands during the `init` load; no second `GET`).
- **Dedupe** — a refresh while another refresh is running SHALL be a no-op.
- **Follow interplay** — a refresh while a follow/unfollow is in flight SHALL be a no-op (the optimistic toggle value stands), and a follow tap SHALL cancel a running refresh, so a read issued before the follow can never land after it and undo the toggle. Once no follow is in flight, a refresh's result is authoritative: it replaces the profile and clears the optimistic follow overlay (adopting the server's `followedByViewer`).
- **Follow re-read** — a follow/unfollow the server accepted SHALL trigger one silent re-read under the same guards, keeping the settled follow value instead of adopting the read's `followedByViewer` (the header city is follower-gated, `mobile-profile-post-tabs`). A failed toggle SHALL re-read nothing.
- **Failure** — a refresh that yields the transport-failure outcome (`ProfileOutcome.NetworkError`) SHALL leave the current phase unchanged. Any other outcome replaces it: `Loaded` refreshes the content (and recovers an `Error` phase to `Content`), and `NotFound` switches to the not-found phase.

#### Scenario: A resume re-read shows a changed username

- **GIVEN** a loaded self profile whose username has since changed on the server
- **WHEN** the screen resumes (e.g. back from Settings)
- **THEN** the profile is re-read for the same user id AND the content renders the new username

#### Scenario: A refresh during the initial load is a no-op

- **GIVEN** the initial profile load is still in flight
- **WHEN** `refresh()` is invoked (the first resume)
- **THEN** no second `loadProfile` call is issued AND the initial load's result renders when it completes

#### Scenario: A refresh while another runs is deduped

- **GIVEN** a loaded profile and a refresh already in flight
- **WHEN** `refresh()` is invoked again
- **THEN** no additional `loadProfile` call is issued

#### Scenario: An in-flight follow survives a refresh

- **GIVEN** an other-user profile with an optimistic follow still in flight
- **WHEN** `refresh()` is invoked
- **THEN** `followedByViewer` keeps the optimistic value AND it settles to the follow's result once the follow completes

#### Scenario: A follow tap cancels a running refresh

- **GIVEN** a refresh in flight that will return the pre-follow state
- **WHEN** the user taps follow before that refresh completes
- **THEN** the refresh is cancelled AND its stale result never replaces the followed state

#### Scenario: After a settled follow the re-read is authoritative

- **GIVEN** a follow that has settled as followed, while the server now reports `followedByViewer = false` (unfollowed elsewhere)
- **WHEN** `refresh()` is invoked
- **THEN** `followedByViewer` becomes `false`

#### Scenario: A NetworkError re-read keeps the current phase

- **GIVEN** a profile in the `Content` phase
- **WHEN** a refresh yields `ProfileOutcome.NetworkError`
- **THEN** the phase stays `Content` with the previously loaded profile

#### Scenario: A re-read recovers from the Error phase

- **GIVEN** a profile in the `Error` phase (the initial load failed)
- **WHEN** a refresh yields `Loaded`
- **THEN** the phase becomes `Content`

#### Scenario: A NotFound re-read replaces the content

- **GIVEN** a profile in the `Content` phase
- **WHEN** a refresh yields `NotFound`
- **THEN** the phase becomes the not-found phase

#### Scenario: A settled follow re-reads the header once

- **GIVEN** an other-user profile read with no `locationCity`, and the next read returns `locationCity = "Jakarta Pusat"`
- **WHEN** the user taps follow and the follow settles as followed
- **THEN** exactly one more `loadProfile` call is issued, the header shows "Jakarta Pusat", AND `followedByViewer` stays `true`

#### Scenario: onResume bumps the resume epoch even when the re-read is skipped

- **GIVEN** the initial profile load is still in flight
- **WHEN** `onResume()` is invoked
- **THEN** `resumeEpoch` increments AND no second `loadProfile` call is issued

### Requirement: Suspension countdown is deferred

This capability SHALL NOT ship a **suspension-countdown** on the profile — `user-profile-read` deliberately does not carry suspension state (it is surfaced at the auth boundary), so there is no backing data. The deferral SHALL be tracked by a `follow-up` GitHub issue. The self `ProfileScreen` SHALL render no suspension field. The former deferral of the **edit-profile** affordance SHIPPED via `profile-edit` (issue #259): the self profile renders the "Edit Profil" entry (§ "The self profile renders an "Edit Profil" entry"); username editing stays in Settings (`mobile-premium-username`). The former deferral of the **post-detail author-identity tap** → profile SHIPPED via `post-detail-tap-to-profile` (issue #455): the `mobile-post-detail` freshness read sources the `authorUserId`, so the `PostDetailRoute` no-author-UUID serialization discipline stands unbroken; the in-scope entries to other-user profiles are the feed-card identity tap (per `mobile-post-card` / `mobile-nearby-timeline` / `mobile-global-timeline`) AND the post-detail header/reply identity taps (per `mobile-post-detail`).

#### Scenario: No suspension field on the self profile

- **GIVEN** a loaded self profile (`isSelf = true`)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no suspension-countdown field is rendered (no shipped endpoint backs it)

### Requirement: The self profile renders an "Edit Profil" entry

When the loaded profile's `isSelf` is true, `ProfileScreen` SHALL render the shared outlined `PillButton` (36 dp high, growing with the text size) labelled "Edit Profil" (`stringResource`, no icon, mockup frame 3) at the height of the avatar, before the settings gear. Activating it SHALL invoke the hoisted `onEditProfile` callback, which the host wires (through `AppShellScreen`) to a push of `EditProfileRoute` (per `profile-edit`); `ProfileScreen` performs no navigation itself. The button SHALL NOT render on an other-user profile.

#### Scenario: The self profile shows the button and it opens the editor

- **GIVEN** a loaded self profile (`isSelf = true`)
- **WHEN** `ProfileScreen` is rendered and "Edit Profil" is activated
- **THEN** the button is present AND `onEditProfile` is invoked once

#### Scenario: An other-user profile has no edit button

- **GIVEN** a loaded other-user profile (`isSelf = false`)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no "Edit Profil" control is present

### Requirement: The profile header stays readable at large text sizes

The profile header SHALL stay readable at every system text size:

- Each count and its label SHALL stay together on one line. When the three pairs do not fit one line, a whole pair SHALL move to the next line; no text is shrunk or cut off.
- When the joined date does not fit next to the city, it SHALL move to the next line as a whole.
- The Premium star SHALL stay beside the name, and the name SHALL break only between words as long as its longest word fits beside the star.
- The actions beside the avatar SHALL keep their whole labels and SHALL move below the avatar when they do not fit beside it.

#### Scenario: Labels stay whole at 200% text on a narrow screen

- **WHEN** a profile is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** "Postingan", "Mengikuti" and "Pengikut" are each one line beside their count, in their scaled size AND none ends in an ellipsis

#### Scenario: The joined date moves down whole

- **WHEN** a profile with a city and a joined date is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** the "Gabung …" text is one line, below the city

#### Scenario: The Premium star does not squeeze the name

- **WHEN** a Premium profile named "Raka Pratama Wijaya" is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** the name breaks only between words AND the Premium star is shown in full beside it

#### Scenario: At normal text size nothing wraps

- **WHEN** the same profile is shown at font scale 1.0
- **THEN** the counts share one line AND the city and the joined date share one line AND the Premium star is beside the name

#### Scenario: The actions keep their labels at 200% text

- **WHEN** another user's profile that the viewer follows is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** "Mengikuti" on the follow toggle is one whole line AND "Kirim pesan" is shown in full AND both lie inside the screen

