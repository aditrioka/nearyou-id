## MODIFIED Requirements

### Requirement: SettingsScreen renders the frame-16 grouped list with its own Scaffold and app bar

`SettingsScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/settings/SettingsScreen.kt`) SHALL render as a **pushed root-stack overlay surface** owning its OWN Material 3 `Scaffold` with the shared 48 dp top bar (`mobile-design-system` § "One 48 dp top bar for every screen") titled via `stringResource(Res.string.settings_title)` ("Pengaturan") and a leading `arrow_back` icon (whose tap pops the back stack), following the `PostDetailScreen` pushed-overlay precedent — this does NOT violate the `mobile-design-system` "the app shell owns a single Scaffold and window insets" requirement, which governs shell-rendered *section* surfaces; root-stack overlay screens keep their own chrome (per `design.md` D2). The screen body SHALL be a scrollable grouped settings list with the canonical mockup-frame-16 section headers — **"Akun"**, **"Premium"**, **"Privasi"**, **"Lainnya"**, in sentence case (other requirements name these sections in capitals) (`dev/mockups/nearyou-screens-mockup.html` frame 16, binding for look/layout per docs/11 § 2.8) — each header sourced via `stringResource`, each row a settings list item (Material leading icon + title + optional subtitle + trailing chevron OR M3 `Switch`). Every row title/subtitle/header SHALL be sourced via `:shared:resources` Compose Multiplatform Resources — NO hardcoded UI string literals SHALL appear in the settings source. The surface SHALL render under `NearYouTheme` correctly in both light and dark schemes, built from theme tokens only (no color/typography literals).

The look:

- A 1 dp line in `surfaceContainerHighest` SHALL stand directly below the top bar, above every section except the first, and above "Keluar", which "Hapus Akun" follows. No line stands between other rows.
- A section header SHALL be bold, in `primary`, and a heading for screen readers.
- A row SHALL be at least 48 dp high, with a 22 dp leading icon, a semibold title of 15 sp on lines of 20 sp and a subtitle of 13 sp. A row without a subtitle, with or without a switch, is not higher than that at font scale 1.0 while its title fits on one line.
- The whole row is the target, on a switch row too.

The pages that Pengaturan opens, and the appeal page, SHALL use the same bar with the same line.

#### Scenario: Settings renders the four section headers and the app bar

- **WHEN** `SettingsScreen` is composed under `NearYouTheme`
- **THEN** the tree contains a top app bar node with text `stringResource(Res.string.settings_title)` and an `arrow_back` affordance AND nodes matching the four section-header strings ("Akun" / "Premium" / "Privasi" / "Lainnya")

#### Scenario: No hardcoded UI strings in the settings source

- **WHEN** the `screens/settings/**` source tree is scanned for string literals used as user-visible text
- **THEN** no hardcoded UI string literal is found (every label/title/subtitle/contentDescription resolves through `Res.string.*`)

#### Scenario: Settings renders under both schemes from theme tokens

- **WHEN** `SettingsScreen` is composed under `NearYouTheme` light and again under dark
- **THEN** it renders without crash in both AND the source contains no hex color literals (theme tokens only)

#### Scenario: Twelve rows fit on a phone

- **GIVEN** a 411 × 914 dp screen with a 24 dp status bar, a 24 dp gesture area and font scale 1.0, and no banner
- **WHEN** `SettingsScreen` is shown
- **THEN** at least twelve settings rows are completely visible

#### Scenario: The whole switch row toggles

- **WHEN** the user taps the title of "Tampilkan preview pesan chat di notifikasi"
- **THEN** the setting changes once AND the row is one screen-reader stop with its on/off state

#### Scenario: A line separates the account rows

- **WHEN** `SettingsScreen` is scrolled to its end
- **THEN** "Keluar" starts at least 4 dp further below the row before it than "Hapus Akun" starts below "Keluar"

### Requirement: Block-list management lists the viewer's blocked users and unblocks them

`BlockedUsersScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/settings/BlockedUsersScreen.kt`) SHALL list the authenticated viewer's outbound blocks by issuing `GET /api/v1/blocks` (via the existing `Auth { bearer }`-interceptor `HttpClient`) and SHALL allow unblocking a listed user by issuing `DELETE /api/v1/blocks/{user_id}`. Each list row SHALL be the shared user row (`mobile-design-system` § "One user row for every list of people") with the blocked user's **display name** and **@username handle** (handle via a `stringResource` format) and, at its end, an outlined "Buka blokir" pill. Only the pill reacts to a tap, and it is disabled while its request is in flight; the row SHALL NOT render the blocked user's UUID or any raw coordinate (PII discipline — the `userId` is held only as the `DELETE` path parameter, never displayed or logged). A successful unblock SHALL remove the row from the list; unblocking is reversible by re-blocking from the user's profile (no undo control is shipped). If the unblock `DELETE` fails (5xx / network), the row SHALL remain in — or be restored to — the list and a non-trapping error SHALL surface: the list SHALL NOT optimistically drop a row whose unblock did not succeed. The screen SHALL render the loading / empty / error states with the shared list-state kit (`mobile-design-system` § "List states share one centered look") — the empty state SHALL show `stringResource(Res.string.blocked_users_empty)` ("Belum ada pengguna yang diblokir"). A terminal `401` on either call SHALL route to the sign-in surface (token-invalid), consistent with the other authenticated screens. The blocked user's `userId` (UUID) SHALL never be logged anywhere in the block package.

#### Scenario: Block list renders the viewer's blocks without UUIDs

- **GIVEN** a MockEngine returning `GET /api/v1/blocks` → `{"blocks":[{"userId":"11111111-1111-1111-1111-111111111111","username":"raka.jkt","displayName":"Raka Pratama","isPremium":false,"createdAt":"2026-06-01T00:00:00Z"}],"nextCursor":null}`
- **WHEN** `BlockedUsersScreen` is rendered
- **THEN** the tree contains "Raka Pratama" and the handle node for "raka.jkt" AND contains NO node whose text contains "11111111-1111-1111-1111-111111111111"

#### Scenario: Unblock issues the DELETE and removes the row

- **GIVEN** a rendered block list with one blocked user `raka.jkt` (`userId = 1111…`) and a MockEngine recording requests
- **WHEN** the unblock affordance on that row is activated and the server responds success
- **THEN** exactly one `DELETE /api/v1/blocks/11111111-1111-1111-1111-111111111111` request was recorded AND the row is removed from the rendered list

#### Scenario: A failed unblock keeps the row and surfaces an error

- **GIVEN** a rendered block list with one blocked user (`userId = 1111…`) and a MockEngine returning `DELETE /api/v1/blocks/{userId}` → `500`
- **WHEN** the unblock affordance on that row is activated
- **THEN** the row remains present in the rendered list AND a non-trapping error is surfaced (no silent optimistic removal, no crash, no sign-in redirect)

#### Scenario: The block package logs no blocked-user identifier

- **WHEN** the block data-seam (`BlockedUsersApiClient`/`Repository`) and `BlockedUsersScreen` sources are scanned
- **THEN** no logging call site passes a blocked user's `userId` (UUID), `username`, or `displayName` as a logged argument

#### Scenario: Empty block list shows the empty-state copy and no error

- **GIVEN** a MockEngine returning `GET /api/v1/blocks` → `{"blocks":[],"nextCursor":null}`
- **WHEN** `BlockedUsersScreen` is rendered
- **THEN** the tree contains a node with text `stringResource(Res.string.blocked_users_empty)` AND renders no error state

#### Scenario: A 401 on the block-list read routes to sign-in

- **GIVEN** a MockEngine returning `GET /api/v1/blocks` → `401`
- **WHEN** `BlockedUsersScreen` loads
- **THEN** a navigation event routing to the sign-in surface is emitted AND no blocked-user rows are rendered

#### Scenario: Only the pill of a blocked user reacts

- **GIVEN** a rendered block list with one blocked user
- **WHEN** the user taps the name on that row
- **THEN** nothing happens: no request, no navigation, AND the row has no click action for a screen reader

#### Scenario: A failed block-list read can be retried

- **GIVEN** a MockEngine returning `GET /api/v1/blocks` → `500` first and one blocked user the second time
- **WHEN** the user taps "Coba lagi" on the failed state
- **THEN** the list is read again AND the blocked user is shown

### Requirement: Consent settings reuse the existing mobile consent seam and submit via PATCH

The Privasi > "Privasi & data" sub-screen `ConsentSettingsScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/settings/ConsentSettingsScreen.kt`) SHALL present the three Material 3 toggles — Analytics, Crash Reporting, Ads Personalization — as settings rows without an icon, the whole row being the target, and SHALL submit the toggle triple via `PATCH /api/v1/user/consent` by **reusing the existing mobile consent seam** (`consent/ConsentApiClient`, `ConsentFlow`, `ConsentOutcome` from `mobile-analytics-consent`) — it SHALL NOT introduce a second consent networking path (anti-patchwork). The submit-outcome mapping SHALL be status-driven with no generic fallthrough (`200` → persist + confirm; `401` → terminal sign-in redirect; `5xx`/IO/`400` → retryable in-screen error), and a double-tap on submit SHALL issue exactly one `PATCH`. The screen and its repository SHALL never log the bearer token, the JWT `sub`, or the PATCH request/response body (PII discipline, reusing the `mobile-analytics-consent` posture; the Ktor `LogLevel` on this path MUST NOT include bodies).

The save affordance SHALL be a filled "Simpan" pill in the top bar, so it is visible wherever the page is scrolled. While a save is in flight it SHALL be disabled and keep its text. The retryable error SHALL stand between the top bar and the scrolling content, SHALL be announced by a screen reader and SHALL go away while the next save is in flight, so that a second failure is announced too.

#### Scenario: Consent submit issues the canonical PATCH with the toggle triple

- **GIVEN** `ConsentSettingsScreen` rendered with Analytics ON, Crash OFF, Ads ON and a MockEngine recording requests
- **WHEN** the save affordance is activated
- **THEN** the captured outbound request is `PATCH /api/v1/user/consent` whose JSON body parses as `{"analytics": true, "crash": false, "ads_personalization": true}`

#### Scenario: Double-tap save issues exactly one PATCH

- **GIVEN** a MockEngine that counts `PATCH /api/v1/user/consent` requests and responds `200` after a brief delay
- **WHEN** the save affordance is tapped twice in rapid succession
- **THEN** exactly one `PATCH /api/v1/user/consent` request was recorded

#### Scenario: A 401 on consent submit routes to sign-in

- **GIVEN** `ConsentSettingsScreen` with a MockEngine returning `PATCH /api/v1/user/consent` → `401`
- **WHEN** the save affordance is activated
- **THEN** a navigation event routing to the sign-in surface is emitted (terminal token-invalid) AND no in-screen retryable error is shown

#### Scenario: Consent sources contain no token/sub/body log argument

- **WHEN** the `screens/settings/**` consent sources and the reused `consent/**` package are scanned
- **THEN** no logging call site passes the bearer token, the `Authorization` header, the JWT `sub`, or the PATCH request/response body as a logged argument

#### Scenario: Save and its error stay visible on a scrolled page

- **GIVEN** `ConsentSettingsScreen` at font scale 2.0 on a 360 × 640 dp screen, scrolled to its end, and a MockEngine returning `PATCH /api/v1/user/consent` → `503`
- **WHEN** the user taps "Simpan"
- **THEN** the error text is visible without scrolling AND "Simpan" is visible and enabled again

#### Scenario: A second failed save is announced again

- **GIVEN** the retryable error is shown
- **WHEN** the user taps "Simpan" again and that save fails too
- **THEN** the error is not shown while the save is in flight AND it is shown again after it

#### Scenario: The whole consent row toggles

- **WHEN** the user taps the label "Analitik penggunaan"
- **THEN** the Analytics toggle changes AND the row is one screen-reader stop with its on/off state
