# mobile-settings Specification

## Purpose
The `mobile-settings` capability is the `:mobile:app` **Settings** surface (mockup frame 16 "Pengaturan") — the last screen of the mobile critical-path live menu. It is reached from the settings gear on the self-profile section. It ships the grouped settings list (Akun / Premium / Privasi / Lainnya) with these backed rows: the Premium username change (→ `mobile-premium-username`), **blocked-users management** (list + unblock over `GET` / `DELETE /api/v1/blocks`), the post-onboarding **analytics-consent toggles** (seeded from the device mirror, refreshed from `GET /api/v1/user/consent` on entry, and saved through the existing `ConsentFlow` `PATCH /api/v1/user/consent` seam), the Premium-gated **hide-distance** and **private-profile** toggles, the all-tier **read-receipts** toggle ("Tanda dibaca", `GET` / `PATCH /api/v1/user/read-receipts`, `chat-read-receipts`), the device-local chat-preview toggle, the two legal links (terms and privacy policy), and **logout** (best-effort server revoke → token wipe → sign-in, per `logout-revocation`). It also ships the off-frame **data export** and **account deletion** (30-day grace + restore) rows, and hosts the "Undang teman" referral entry (`mobile-referral`), the "Pertanyaan umum" row (`mobile-faq`) and the Akun "Edit profil" row, which pushes the Edit Profil screen (`profile-edit`). "Kelola langganan" opens the subscription page of the store. The remaining frame-16 row ("Perjalanan Premium") shows a non-writing "Segera hadir" affordance. It owns the `SettingsRoute` root-stack contract + push semantics. No Flyway migration; each backend endpoint it calls is owned by its own capability.
## Requirements
### Requirement: SettingsRoute and its sub-routes are serializable parameterless NavKeys pushed onto the root back stack

The mobile app SHALL add three `@Serializable data object` NavKeys to `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/NavKeys.kt` — `SettingsRoute`, `BlockedUsersRoute`, and `ConsentSettingsRoute` — each registered in the `AppNavSerialization` polymorphic `SerializersModule` (required for iOS back-stack saveability, where Nav3 reflection-based serialization is unavailable, per `mobile-app-scaffold` "Back stack uses serializable NavKey routes"). All three SHALL carry NO identity payload (the user identity lives in the persisted token, never in the serialized back stack). The settings surfaces SHALL be appended onto the **root** back stack (above the section shell), so they overlay the section `NavigationBar` exactly as `PostDetailRoute` / `PostCreationRoute` do — they SHALL NOT introduce a per-tab `NavDisplay` back stack (still deferred per GitHub issue [#189](https://github.com/aditrioka/nearyou-id/issues/189) `mobile-home-tab-host-per-tab-backstacks`).

#### Scenario: Settings NavKeys round-trip through the nav serializer

- **WHEN** each of `SettingsRoute`, `BlockedUsersRoute`, `ConsentSettingsRoute` is serialized and deserialized via the `AppNavSerialization` polymorphic module
- **THEN** each round-trips to an equal value (registered in the `SerializersModule`) AND carries no identity payload field

#### Scenario: Opening settings appends onto the root back stack over the shell

- **GIVEN** the authenticated section shell composed over a test root back stack
- **WHEN** the settings entry is invoked
- **THEN** `SettingsRoute` is appended onto the root back stack (the surface overlays the bottom `NavigationBar`) AND no per-tab `NavDisplay` back stack is created

### Requirement: mobile-settings owns the SettingsRoute contract and push semantics

The `mobile-settings` capability SHALL own the `SettingsRoute` contract and its push semantics: `SettingsScreen` is a **root**-stack overlay reached by appending `SettingsRoute` onto the root back stack (above `HomeRoute`, overlaying the bottom `NavigationBar`), with the `entry<SettingsRoute>` → `SettingsScreen` mapping owned in `AppEntryProvider`. `SettingsRoute` SHALL be `@Serializable` and registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (the iOS-saveable back stack requirement). The in-app **entry affordance** that triggers this push SHALL be the settings gear on the **self**-profile section (`mobile-profile`'s `ProfileScreen`, which hoists it as `onSettings`): `AppShellScreen` forwards its `onOpenSettings` callback to the Profil section's `ProfileScreen.onSettings`, and the shell call site in `AppEntryProvider` wires `onOpenSettings` to `backStack.add(SettingsRoute)` — neither `ProfileScreen` nor `AppShellScreen` holds a back-stack reference. The gear SHALL render on the self-profile section only and SHALL NOT render on the other-user profile overlay. (The gear shipped in PR [#312](https://github.com/aditrioka/nearyou-id/pull/312), closing [#288](https://github.com/aditrioka/nearyou-id/issues/288).)

#### Scenario: SettingsRoute is a serializable root-stack route mapped to SettingsScreen

- **GIVEN** the app navigation graph
- **WHEN** `SettingsRoute` is appended onto the root back stack
- **THEN** `AppEntryProvider` maps it to `SettingsScreen` as a root-stack overlay AND `SettingsRoute` round-trips through the polymorphic `SerializersModule` (iOS-saveable)

#### Scenario: The self-profile settings gear pushes SettingsRoute

- **GIVEN** `ProfileScreen` rendered as the self-profile section with a recording `onSettings` callback
- **WHEN** the settings gear (test tag `PROFILE_SETTINGS_TAG`) is tapped
- **THEN** `onSettings` is invoked exactly once

#### Scenario: The shell forwards the gear to onOpenSettings

- **GIVEN** `AppShellScreen` composed with a recording `onOpenSettings` and the Profil section selected
- **WHEN** the self-profile settings gear (test tag `PROFILE_SETTINGS_TAG`) is tapped
- **THEN** `onOpenSettings` is invoked (the `AppEntryProvider` call site wires it to `backStack.add(SettingsRoute)`)

#### Scenario: The settings gear is absent on the other-user profile overlay

- **GIVEN** `ProfileScreen` rendered as an other-user profile overlay (a non-null `onBack`, as the `ProfileRoute` entry passes)
- **WHEN** the loaded profile renders
- **THEN** no settings-gear node (test tag `PROFILE_SETTINGS_TAG`) exists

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

### Requirement: Backed rows are wired; deferred rows show a non-writing "Segera hadir" affordance and ship no dead control

Per the operator's mockup-faithful-shell scope decision, `SettingsScreen` SHALL render ALL frame-16 rows, partitioned into **backed** rows (wired to a real destination/action) and **deferred** rows (no backend yet). The backed rows are exactly: Akun > "Edit profil" (→ `EditProfileRoute`, per the `profile-edit` capability — pushed for every tier; the edit screen reads the self profile itself, so `SettingsScreen` adds no read for it), Akun > "Ganti username" (→ `UsernameCustomizationRoute`; the route-scoped screen owns the Free/Premium gate, so the row never diverts a Free user to the paywall itself. The row reflects the `mobile-premium-username` § "The Settings entry shows the proactive cooldown and the downgrade banner" entry state, read by a NavEntry-scoped `SettingsUsernameEntryViewModel` over the self profile: during the proactive 30-day cooldown it is disabled with the day countdown as its subtitle and pushes nothing; otherwise it pushes the route, and a previously-customized Free user also sees the retained-username banner at the top of the list. That self read is the screen's only self-profile read and drives nothing but this row and banner), **Premium > "Kelola langganan" (→ the subscription page of the device's store, see below)**, Privasi > "Pengguna diblokir" (→ `BlockedUsersRoute`), Privasi > "Privasi & data" (→ `ConsentSettingsRoute`), **Privasi > "Sembunyikan jarak" (a Premium-gated toggle wired to `PATCH /api/v1/user/hide-distance`, per the `hide-distance` capability)**, **Privasi > "Profil privat" (a Premium-gated toggle wired to `PATCH /api/v1/user/private-profile`, per the `private-profile` capability)**, **Privasi > "Tampilkan preview pesan chat di notifikasi" (a local, all-tiers toggle wired to `NotificationContentPreference`, per the `mobile-push-message-handling` capability — no backend call)**, **Privasi > "Tanda dibaca" (an all-tiers toggle wired to `PATCH /api/v1/user/read-receipts`, per the `chat-read-receipts` capability and § "Settings offers the read-receipts switch")**, Lainnya > "Ketentuan Layanan" and Lainnya > "Kebijakan Privasi" (→ the two published pages, per § "The legal rows open the published pages"), **Lainnya > "Pertanyaan umum" (→ `FaqRoute`, per the `mobile-faq` capability — a static page, for every tier)**, and Lainnya > "Keluar" (logout). The only deferred row is Premium > "Perjalanan Premium". A deferred row SHALL render its mockup icon/title/subtitle but its activation SHALL surface a non-trapping "Segera hadir" affordance (a snackbar / inert state via `stringResource(Res.string.settings_coming_soon)`) and SHALL perform **no backend write and no navigation to a non-existent destination**. Each deferred row SHALL be tracked by a follow-up GitHub issue (label `follow-up` + `mobile`).

The "Kelola langganan" row SHALL open the store's own subscription page through the platform URL opener (`LocalUriHandler`), for every tier: `https://play.google.com/store/account/subscriptions` on Android, `https://apps.apple.com/account/subscriptions` on iOS. Its subtitle SHALL name that same store ("Kelola lewat Google Play" / "Kelola lewat App Store"), with the store name from `store_name_android` / `store_name_ios`. The app changes no subscription itself and issues no backend request for this row. When no app on the device can open the address, the tap SHALL do nothing and the page stays, as for the legal rows (§ "The legal rows open the published pages").

The "Sembunyikan jarak" row is a Material 3 `Switch` row reflecting the caller's current `hide_distance_opt_in` state, **seeded on screen open via `GET /api/v1/user/hide-distance`** (which also returns whether the caller is effectively Premium). For an **effectively-Premium** caller it is interactive: toggling it issues `PATCH /api/v1/user/hide-distance` with the new value and reflects the persisted result; on write failure (5xx / network) it reverts to the prior state and surfaces a non-trapping error (no optimistic stick). For a **Free** caller it is NOT interactive — it renders the Premium upsell / disabled affordance (mirroring the username-customization Premium-entry pattern) and issues no write. Its title/subtitle SHALL be sourced via `:shared:resources` Compose Multiplatform Resources (no hardcoded literals).

The "Profil privat" row is a Material 3 `Switch` row reflecting the caller's current `private_profile_opt_in` state, **seeded on screen open via `GET /api/v1/user/private-profile`** (which also returns whether the caller is effectively Premium). For an **effectively-Premium** caller it is interactive: toggling it issues `PATCH /api/v1/user/private-profile` with the new value and reflects the persisted result; on write failure (5xx / network) it reverts to the prior state and surfaces a non-trapping error (no optimistic stick). For a **Free** caller it is NOT interactive — it renders the Premium upsell / disabled affordance (mirroring the "Sembunyikan jarak" / username-customization Premium-entry pattern) and issues no write. Because `private_profile_opt_in` is on the `@allow-privacy-write` invariant surface, the row's interactive write SHALL go through the new `private-profile` endpoint ONLY (it issues no other `UPDATE users` path). Its title/subtitle SHALL be sourced via `:shared:resources` Compose Multiplatform Resources (no hardcoded literals).

During the post-purchase webhook-lag window (`mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window") the screen's seed read can still report a caller who just bought as Free, so "Sembunyikan jarak" / "Profil privat" stay non-interactive. Tapping either then SHALL surface `premium_activating_body` in place of its "Aktifkan Premium untuk…" upsell (`settings_hide_distance_premium_only` / `settings_private_profile_premium_only`), and still issue no write. The screen reads `purchaseConfirmed` only to choose that snackbar copy and to hide the retained-username banner (`mobile-premium-username` § "The Settings entry shows the proactive cooldown and the downgrade banner"). It is not an `isPremium` signal: it gates no row, and the rows' Free/Premium state still comes from the seed reads. The rows unlock on the next screen open once the server tier has flipped.

The "Tampilkan preview pesan chat di notifikasi" row (`docs/03` § "User Toggle in Settings") is a Material 3 `Switch` row over the **device-local** notification content-privacy preference — NOT Premium-gated, available to all tiers, and issuing **no backend request** in any state. It is seeded on screen open from `NotificationContentPreference.previewEnabled()` (default OFF/private when never written) and toggling it writes via `NotificationContentPreference.setPreviewEnabled(...)` ONLY — no parallel store — so on iOS the value lands in the `group.id.nearyou.shared` App-Group suite the NSE reads. Its title SHALL be sourced via `:shared:resources` Compose Multiplatform Resources (no hardcoded literals).

#### Scenario: A deferred row surfaces "Segera hadir" and writes nothing

- **GIVEN** `SettingsScreen` composed over a MockEngine that records all outbound requests
- **WHEN** the deferred row "Perjalanan Premium" is activated
- **THEN** the "Segera hadir" affordance (`stringResource(Res.string.settings_coming_soon)`) is shown AND no outbound request is recorded (no write, no navigation to a missing destination)

#### Scenario: The "Kelola langganan" row opens the store's subscription page

- **GIVEN** `SettingsScreen` composed with a recording URL opener
- **WHEN** "Kelola langganan" is activated
- **THEN** exactly one URL is opened: `https://play.google.com/store/account/subscriptions` on Android, `https://apps.apple.com/account/subscriptions` on iOS AND the subtitle names the same store AND no "Segera hadir" affordance is shown

#### Scenario: "Kelola langganan" without an app for the address keeps the page

- **GIVEN** a URL opener that throws, as Android's does when no app can open the address
- **WHEN** "Kelola langganan" is activated
- **THEN** Pengaturan is still shown and the app does not close

#### Scenario: Backed rows navigate to their wired destinations

- **GIVEN** `SettingsScreen` composed over a test root back stack
- **WHEN** "Pengguna diblokir" and then "Privasi & data" are activated
- **THEN** `BlockedUsersRoute` and `ConsentSettingsRoute` respectively are appended onto the root back stack

#### Scenario: Premium caller toggling "Sembunyikan jarak" issues the PATCH

- **GIVEN** an effectively-Premium caller and `SettingsScreen` composed over a MockEngine recording requests, with the toggle initially off
- **WHEN** the "Sembunyikan jarak" switch is toggled on AND the server responds success
- **THEN** exactly one `PATCH /api/v1/user/hide-distance` with `{"hideDistance": true}` is recorded AND the switch reflects the on state

#### Scenario: Premium caller toggling "Profil privat" issues the PATCH

- **GIVEN** an effectively-Premium caller and `SettingsScreen` composed over a MockEngine recording requests, with the toggle initially off
- **WHEN** the "Profil privat" switch is toggled on AND the server responds success
- **THEN** exactly one `PATCH /api/v1/user/private-profile` with `{"privateProfile": true}` is recorded AND the switch reflects the on state

#### Scenario: Free caller sees the upsell on "Profil privat" and issues no write

- **GIVEN** a Free caller and `SettingsScreen` composed over a MockEngine recording requests
- **WHEN** the "Profil privat" row is activated
- **THEN** the Premium upsell / disabled affordance is shown AND no `PATCH /api/v1/user/private-profile` request is recorded

#### Scenario: A failed "Profil privat" toggle reverts and surfaces an error

- **GIVEN** an effectively-Premium caller with the "Profil privat" toggle off and a MockEngine returning `PATCH /api/v1/user/private-profile` → `500`
- **WHEN** the switch is toggled on
- **THEN** the switch returns to the off state AND a non-trapping error is surfaced (the toggle does not optimistically stick on a failed write)

#### Scenario: Free caller sees the upsell and issues no write

- **GIVEN** a Free caller and `SettingsScreen` composed over a MockEngine recording requests
- **WHEN** the "Sembunyikan jarak" row is activated
- **THEN** the Premium upsell / disabled affordance is shown AND no `PATCH /api/v1/user/hide-distance` request is recorded

#### Scenario: A failed toggle reverts and surfaces an error

- **GIVEN** an effectively-Premium caller with the toggle off and a MockEngine returning `PATCH /api/v1/user/hide-distance` → `500`
- **WHEN** the switch is toggled on
- **THEN** the switch returns to the off state AND a non-trapping error is surfaced (the toggle does not optimistically stick on a failed write)

#### Scenario: The "Ganti username" row pushes UsernameCustomizationRoute outside the cooldown

- **GIVEN** `SettingsScreen` composed over a test root back stack, with the username entry state `Open` (no self profile bound, or a self read outside the cooldown)
- **WHEN** "Ganti username" is activated
- **THEN** `UsernameCustomizationRoute` is appended onto the root back stack (the route-scoped screen then resolves Premium status and renders the editor or the gate) AND the activation issues no "Segera hadir" affordance — the row is no longer deferred — and no paywall is pushed from Settings

#### Scenario: The "Ganti username" row is disabled during the proactive cooldown

- **GIVEN** `SettingsScreen` whose self read reports a Premium caller who changed their username 16 days ago
- **WHEN** "Ganti username" is activated
- **THEN** the row shows "Ganti username berikutnya tersedia dalam 14 hari." AND no route is appended

#### Scenario: Toggling the chat-preview row persists locally and issues no network request

- **GIVEN** `SettingsScreen` composed over a MockEngine that records all outbound requests, with an in-memory `NotificationContentPreference` seeded unset
- **WHEN** the "Tampilkan preview pesan chat di notifikasi" switch (initially off — the private default) is toggled on
- **THEN** the switch reflects the on state AND `previewEnabled()` on the preference returns `true` AND no outbound request is recorded

#### Scenario: The chat-preview row seeds from the stored preference

- **GIVEN** an in-memory `NotificationContentPreference` whose store holds `true`
- **WHEN** `SettingsScreen` is composed
- **THEN** the "Tampilkan preview pesan chat di notifikasi" switch renders in the on state

#### Scenario: A buyer in the lag window gets the activating notice on the Premium toggles

- **GIVEN** `SettingsScreen` whose hide-distance and private-profile seed reads report `premium = false` AND a Koin graph binding a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run
- **WHEN** the caller taps "Sembunyikan jarak", and separately "Profil privat"
- **THEN** each surfaces `premium_activating_body` AND not its `settings_*_premium_only` upsell AND no `PATCH` is recorded

#### Scenario: The "Edit profil" row pushes EditProfileRoute

- **GIVEN** `SettingsScreen` composed over a test root back stack
- **WHEN** "Edit profil" is activated
- **THEN** `EditProfileRoute` is appended onto the root back stack AND no "Segera hadir" affordance is shown

#### Scenario: The "Pertanyaan umum" row pushes FaqRoute

- **GIVEN** `SettingsScreen` composed over a test root back stack
- **WHEN** "Pertanyaan umum" is activated
- **THEN** `FaqRoute` is appended onto the root back stack AND no "Segera hadir" affordance is shown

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

### Requirement: The block-list data seam mirrors the established ApiClient → Repository → sealed-Outcome pattern

The block-list read/unblock SHALL be implemented behind the project's standard mobile data seam (docs/11 § 2.6, the pattern the timeline + consent seams already use): a `BlockedUsersApiClient` (the HTTP boundary), a `BlockedUsersRepository` (mapping DTOs → domain + exposing a sealed outcome), and a sealed `BlockedUsersOutcome` (success / terminal-401 / retryable-error) — NOT a second bespoke networking pattern (anti-patchwork, docs/11 Pattern Registry). The response DTO SHALL match the shipped wire shape of `GET /api/v1/blocks` field-for-field: `BlockListResponse { blocks: List<BlockListItem>, nextCursor: String? }` where `BlockListItem { userId: String, username: String, displayName: String, isPremium: Boolean, createdAt: String }` — all bare camelCase (the shipped `BlockRoutes.kt` wire), parsed with `ignoreUnknownKeys`. The `nextCursor` cursor SHALL be threaded for load-more pagination (append the next page on scroll-end); if pagination wiring is deferred, the first page SHALL still render and the deferral SHALL be recorded as a follow-up GitHub issue (label `follow-up`).

#### Scenario: Block-list DTO parses the shipped wire shape

- **WHEN** the canonical `GET /api/v1/blocks` JSON (camelCase `userId`/`username`/`displayName`/`isPremium`/`createdAt` + `nextCursor`) is decoded by `BlockListResponse`
- **THEN** the fields populate correctly AND an unknown extra key does not fail the parse (`ignoreUnknownKeys`)

#### Scenario: A retryable error surfaces an error state, not a crash

- **GIVEN** a MockEngine returning `GET /api/v1/blocks` → `500`
- **WHEN** `BlockedUsersScreen` loads
- **THEN** the repository emits the retryable-error outcome AND the screen renders its error state (no crash, no sign-in redirect)

### Requirement: Consent settings reuse the existing mobile consent seam and submit via PATCH

The Privasi > "Privasi & data" sub-screen `ConsentSettingsScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/settings/ConsentSettingsScreen.kt`) SHALL present the three Material 3 toggles — Analytics, Crash Reporting, Ads Personalization — as settings rows without an icon, the whole row being the target, and SHALL submit the toggle triple via `PATCH /api/v1/user/consent` by **reusing the existing mobile consent seam** (`consent/ConsentApiClient`, `ConsentFlow`, `ConsentOutcome` from `mobile-analytics-consent`) — it SHALL NOT introduce a second consent networking path (anti-patchwork). The submit-outcome mapping SHALL be status-driven with no generic fallthrough (`200` → persist + confirm; `401` → terminal sign-in redirect; `5xx`/IO/`400` → retryable in-screen error), and a double-tap on submit SHALL issue exactly one `PATCH`. The screen and its repository SHALL never log the bearer token, the JWT `sub`, or the PATCH request/response body (PII discipline, reusing the `mobile-analytics-consent` posture; the Ktor `LogLevel` on this path MUST NOT include bodies).

The save affordance SHALL be a filled "Simpan" pill in the top bar, so it is visible wherever the page is scrolled. While a save is in flight it SHALL be disabled and keep its text. The retryable error SHALL stand between the top bar and the scrolling content, SHALL be announced by a screen reader and SHALL go away while the next save is in flight, so that a second failure is announced too.

After a successful save the screen SHALL show "Pilihan tersimpan" (`settings_consent_saved`, via `:shared:resources`) in a Material snackbar whose text is itself a polite live region, so TalkBack and VoiceOver announce it. It SHALL show it once per successful save: a second successful save SHALL show it again, also when the message of the first one is still visible, and neither a rotation nor a return to the page SHALL show it again. Starting a save SHALL take the message of the previous one away, so the confirmation and the retryable error never stand together. A save that is refused because the save of an earlier visit is still running was not sent, and SHALL show the retryable error. The consent page at sign-up is not part of this: it moves on after saving.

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

#### Scenario: A successful save is confirmed and announced

- **GIVEN** `ConsentSettingsScreen` and a server answering `PATCH /api/v1/user/consent` with `200`
- **WHEN** the user taps "Simpan"
- **THEN** "Pilihan tersimpan" is visible AND its text is a polite live region AND no retryable error is shown

#### Scenario: A second successful save is confirmed again

- **GIVEN** "Pilihan tersimpan" is still visible after a successful save
- **WHEN** the user taps "Simpan" again and that save succeeds too
- **THEN** the message is not shown while the save is in flight AND it is shown again after it

#### Scenario: The confirmation is not repeated by a rotation or a return to the page

- **GIVEN** "Pilihan tersimpan" was shown after a successful save
- **WHEN** the screen is composed anew with the same view model
- **THEN** the message is not shown

#### Scenario: A failed save shows no confirmation

- **GIVEN** "Pilihan tersimpan" is still visible after a successful save
- **WHEN** the user taps "Simpan" again and that save fails with `503`
- **THEN** the retryable error is shown AND "Pilihan tersimpan" is not

#### Scenario: A save refused because another one is running shows the error

- **GIVEN** a save started on an earlier visit to the page is still in flight
- **WHEN** the user opens the page again and taps "Simpan"
- **THEN** no second `PATCH` is sent AND the retryable error is shown

### Requirement: Consent settings initialize from the last-submitted snapshot, falling back to the V2 safe defaults

`ConsentSettingsScreen` SHALL render its first frame from the durable on-device consent snapshot, falling back to the V2 column defaults (**analytics OFF, crash ON, ads OFF**) when no snapshot exists. It SHALL then refresh from the server:

- **First frame.** The snapshot holds the last server-acknowledged triple. It is written on each successful `PATCH` and by the sign-in reconcile (`mobile-analytics-consent`). This gives an instant render with no spinner.
- **Server read.** On entry, its ViewModel SHALL read `GET /api/v1/user/consent` (`analytics-consent-update`) through the reused `ConsentFlow` seam and the app-wide `ConsentReconciler` (the same instance the sign-in reconcile uses).
- **Applying the result.** When the read succeeds AND the user has neither changed a toggle nor started a save since entry, the toggles SHALL take the server values. The reconciler SHALL write them to the snapshot and apply the `crash` value immediately (`CrashReportingController.applyConsent`). So a value changed on another device is reflected.
- **Default read into an empty mirror.** A read equal to the V2 defaults SHALL NOT be written into an EMPTY snapshot, because the snapshot doubles as the RootRouter re-gate's completion flag (`mobile-analytics-consent`). The toggles still show it. A non-empty snapshot is always overwritten.
- **Late result.** When the user has already acted, the read result SHALL be discarded entirely: it neither moves the switches nor overwrites the snapshot, so a newer save is never clobbered by an older read.
- **Failed read.** A failed read (non-`200`, transport error, timeout) SHALL keep the snapshot-seeded state, show no error, and change no state. A terminal `401` stays owned by the shared client's session-expiry path.
- **Save outliving the screen.** A save already in flight when the user leaves the screen SHALL still complete and, on `200`, mirror the submitted triple to the snapshot and the crash gate, unless a new session (sign-in / sign-up) started meanwhile: then it SHALL leave the new account's snapshot and crash gate untouched. A read still in flight when another instance's save is mirrored, or when a session starts, SHALL be discarded.

The persisted snapshot value SHALL always be a server-acknowledged triple: the submitted triple once its `PATCH` returns `200` (the server stores exactly that full object), or the `GET` read. It is never a client-side guess. The initial state SHALL be injectable for testability, not read from wall-clock or platform state. The consent settings ViewModel SHALL expose ONE `StateFlow` UI state projected via `stateIn` (docs/11 §2.2).

#### Scenario: No prior submit → toggles default to analytics OFF, crash ON, ads OFF

- **GIVEN** no persisted consent snapshot on the device AND a consent read that is unavailable
- **WHEN** `ConsentSettingsScreen` is rendered
- **THEN** the toggle state is `analytics = false`, `crash = true`, `ads_personalization = false` (the V2 default) AND no snapshot is written

#### Scenario: A prior submit seeds the toggles from the snapshot

- **GIVEN** a persisted snapshot `{analytics = true, crash = true, ads_personalization = false}` from an earlier successful submit AND a consent read that is unavailable
- **WHEN** `ConsentSettingsScreen` is rendered
- **THEN** the toggles initialize to `analytics = true, crash = true, ads_personalization = false` (the snapshot, not the V2 default)

#### Scenario: The server read replaces the seed when the user has not acted

- **GIVEN** a persisted snapshot `{analytics = false, crash = true, ads_personalization = false}` AND a consent read returning `{analytics = true, crash = false, ads_personalization = true}` (changed on another device) AND a recording crash-consent callback
- **WHEN** the consent settings ViewModel is constructed and the read completes before any user interaction
- **THEN** the toggles show `analytics = true, crash = false, ads_personalization = true` AND the snapshot store now holds that triple AND the crash-consent callback received `false`

#### Scenario: A V2-default read does not fill an empty snapshot

- **GIVEN** no persisted snapshot AND a consent read returning the V2 default `{analytics = false, crash = true, ads_personalization = false}`
- **WHEN** the consent settings ViewModel is constructed and the read completes before any user interaction
- **THEN** the toggles show the V2 default AND `ConsentSnapshotStore.read()` is still `null`

#### Scenario: A read that resolves after the user acted is discarded

- **GIVEN** a consent read that suspends AND a persisted snapshot `{analytics = false, crash = true, ads_personalization = false}`
- **WHEN** the user toggles Analytics ON, or saves (whether the save then succeeds or fails), and only then the read resolves with `{analytics = false, crash = false, ads_personalization = true}`
- **THEN** the toggles still show the user's Analytics ON AND the snapshot store is not overwritten by the read AND no crash-consent callback fires from the read

#### Scenario: A successful submit updates the persisted snapshot

- **GIVEN** `ConsentSettingsScreen` with the user toggling Analytics ON and submitting, the server responding `200`
- **WHEN** the persisted snapshot is read back
- **THEN** the snapshot holds the submitted triple the `200` acknowledged (so a later settings re-entry initializes to it)

#### Scenario: A snapshot written by one instance seeds a freshly reconstructed instance

- **GIVEN** a shared durable on-device snapshot store and a first consent state-holder that submits `{analytics = true, crash = true, ads_personalization = false}` and receives `200`
- **WHEN** a SECOND consent state-holder is constructed from the SAME store (simulating a later app entry / process restart — NOT the same in-memory instance)
- **THEN** the second instance initializes its toggles to `{analytics = true, crash = true, ads_personalization = false}` (read back from the durable store, not the V2 default)

#### Scenario: A save in flight when Settings is left still completes and mirrors the triple

- **GIVEN** a save of `{analytics = false, crash = false, ads_personalization = false}` whose `PATCH` is still in flight
- **WHEN** the user leaves the screen (its ViewModel is cleared) and the `PATCH` then returns `200`
- **THEN** the snapshot holds that triple AND the crash-consent callback received `false`

#### Scenario: A save landing after a new session started leaves the new account's mirror alone

- **GIVEN** a save whose `PATCH` is still in flight
- **WHEN** a new session starts (the mirror is cleared, then the next account's consent is written) and only then the `PATCH` returns `200`
- **THEN** the snapshot still holds the next account's triple AND no crash-consent callback fires from the save

#### Scenario: A read answered before another instance's save landed is discarded

- **GIVEN** a re-entered settings instance whose read is in flight AND an earlier instance that saves `{analytics = false, crash = false, ads_personalization = false}` with `200`
- **WHEN** the read resolves afterwards with an older triple
- **THEN** the snapshot still holds the saved triple

### Requirement: Logout clears the token store and routes to sign-in

The Lainnya > "Keluar" row SHALL, after a confirmation dialog (`stringResource` copy: title + body + confirm/cancel), first best-effort revoke the session server-side and then clear the persisted session by wiping `SecureTokenStore` and emit a navigation event routing to the sign-in surface via `replaceAll` (so the authenticated back stack is cleared and a system back gesture cannot return to the authenticated surface). The confirm and cancel affordances SHALL be sourced via `:shared:resources`.

The server-side revoke SHALL be a single `POST /api/v1/auth/logout` call carrying the stored refresh token and, when `FcmTokenProvider` yields one, the device's current FCM token as `fcm_token` — issued BEFORE the token wipe (the call needs the still-stored Bearer). The call is best-effort: any transport failure, timeout, or non-2xx response SHALL be swallowed (a token-free diagnostic line MAY be logged) and SHALL NOT block, delay indefinitely, or abort the local wipe and re-route — logout MUST complete locally even when fully offline. No retry is attempted; a missed revoke degrades to client-side-only logout (the refresh token expires naturally).

#### Scenario: Confirming logout revokes server-side then wipes the token store and routes to sign-in

- **GIVEN** `SettingsScreen` with a populated `SecureTokenStore` and the logout confirmation dialog shown
- **WHEN** the confirm affordance is activated
- **THEN** `POST /api/v1/auth/logout` is issued with the stored refresh token (and the current FCM token when available) BEFORE the wipe, AND `SecureTokenStore` is cleared AND a navigation event routing to the sign-in surface via `replaceAll` is emitted

#### Scenario: Server-call failure still signs the user out locally

- **GIVEN** the logout confirmation dialog shown over a populated `SecureTokenStore` and a failing network (the logout call throws or returns non-2xx)
- **WHEN** the confirm affordance is activated
- **THEN** `SecureTokenStore` is cleared AND the `replaceAll` navigation event is emitted regardless of the failure

#### Scenario: Cancelling logout leaves the session intact

- **GIVEN** the logout confirmation dialog shown over a populated `SecureTokenStore`
- **WHEN** the cancel affordance is activated
- **THEN** `SecureTokenStore` is unchanged AND no logout request is issued AND no navigation event is emitted (the dialog dismisses)

### Requirement: Settings state holders are scoped to their NavEntry routes

`SettingsScreen`'s logout/state holder, `BlockedUsersScreen`'s `BlockedUsersViewModel`, and the consent sub-screen's view model SHALL each be resolved via `viewModel { }` scoped to their respective NavEntry (`SettingsRoute` / `BlockedUsersRoute` / `ConsentSettingsRoute`), per the established mobile state-holder Pattern Registry entry (docs/11 § 2.2) — NOT a new state pattern. Their dependencies (the API clients / repositories, `SecureTokenStore`) SHALL be provided through the existing Koin module and resolve at runtime.

Additionally, `BlockedUsersViewModel` SHALL expose exactly ONE `uiState: StateFlow<BlockedUsersUiState>` produced via `combine(_outcome, initialLoad) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BlockedUsersUiState.Loading)`, whose projection delegates to the unchanged pure `blockedUsersUiState(outcome, isInitialLoad)` function (reused, not reimplemented) — so the outcome→state mapping is owned by the ViewModel and is NOT recomputed in the composable (docs/11 §2.2). The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState` (which projects to `Loading` until the first outcome arrives); it SHALL NOT be a separate public flow. The raw fetched `BlockedUsersOutcome` SHALL remain exposed as the ViewModel's domain-state seam (a `StateFlow<BlockedUsersOutcome?>`, not a `BlockedUsersUiState`): the `unblock(userId)` action reads/writes it (non-optimistic row removal) and routes a terminal `401` through it, and the white-box ViewModel tests assert on it. The `isRefreshing` / `unblockError` (one-shot snackbar) / `unblocking` (in-flight row set) signals SHALL stay SEPARATE flows, NOT folded into `uiState`. `BlockedUsersScreen` SHALL collect that single `uiState` via `collectAsStateWithLifecycle()` for rendering and SHALL NOT recompute `blockedUsersUiState(...)` in the composable; it MAY still observe the raw `outcome` for the terminal-`401` → sign-in navigation side-effect (a side-effect, not a re-derivation of the rendered state).

#### Scenario: The settings view models resolve from Koin at their route scope

- **WHEN** the Koin graph is validated (a Koin-resolution test) for the settings module
- **THEN** `BlockedUsersViewModel`, the consent settings view model, and the settings/logout holder each resolve with all dependencies satisfied

#### Scenario: BlockedUsersViewModel exposes one uiState StateFlow via stateIn delegating to the pure projection

- **WHEN** inspecting `BlockedUsersViewModel`
- **THEN** it exposes a single `uiState: StateFlow<BlockedUsersUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BlockedUsersUiState.Loading)` AND for the held `(outcome, isInitialLoad)` its value equals `blockedUsersUiState(outcome, isInitialLoad)` (the pure function is reused, not reimplemented) AND the initial-load flag is NOT exposed as a separate public flow

#### Scenario: BlockedUsersScreen observes the entry-scoped ViewModel's single uiState, not a composition-local projection

- **WHEN** inspecting the block-list composable in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/settings/BlockedUsersScreen.kt`
- **THEN** the screen collects the ViewModel's single `uiState` via `collectAsStateWithLifecycle()` for rendering AND does NOT recompute `blockedUsersUiState(...)` in the composable over a separately-collected `isInitialLoad` flow AND the terminal-`401` → sign-in routing is driven from the raw `outcome` seam (a navigation side-effect)

#### Scenario: uiState retains the resolved state across a fresh collector (configuration-change proxy)

- **GIVEN** a `BlockedUsersViewModel` whose load resolved to a `Loaded` outcome so `uiState.value` is `Content`
- **WHEN** the screen composition is recreated (the configuration-change case) and a fresh collector re-collects the same entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` is still `Content` (the outcome was retained by the entry-scoped ViewModel, not reset to `Loading`)

### Requirement: Settings ships its test trio and excludes the screen tests from the Release variant

The change SHALL ship: (1) Robolectric `*ScreenTest`s for `SettingsScreen` and `BlockedUsersScreen` (and the consent settings sub-screen), each added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention — the `ui-test-manifest` host activity is debug-only); (2) `commonTest`s covering the block-list DTO parse (shipped camelCase wire + unknown-key tolerance), the block-list/consent UI-state projections, the consent local-snapshot initialization (no-snapshot → V2 default; snapshot → snapshot), the no-dead-write deferred-row behavior, and the Koin resolution; (3) an `iosTest` flow (mirroring the existing screen iOS flow tests, e.g. `NearbyTimelineFlowIosTest`) exercising the settings surface on the simulator with Kotlin/Native-legal test function names.

#### Scenario: Screen tests are present and Release-excluded

- **WHEN** inspecting the mobile test sources and `mobile/app/build.gradle.kts`
- **THEN** `SettingsScreenTest` and `BlockedUsersScreenTest` exist under `androidUnitTest` AND both are named in the Release-variant test-exclude list

#### Scenario: commonTest covers the projections, snapshot init, and Koin resolution

- **WHEN** inspecting the `commonTest` sources
- **THEN** tests exist for the block-list DTO parse, the block-list / consent UI-state projections, the consent snapshot init (no-snapshot → V2 default; snapshot → snapshot; reconstruct → seed), and the settings Koin resolution

#### Scenario: An iOS flow test exercises the settings surface

- **WHEN** inspecting `mobile/app/src/iosTest/...`
- **THEN** a settings flow test exists (open settings → block list → consent → back) with Kotlin/Native-legal test function names

### Requirement: Settings offers account deletion with a 30-day grace and in-grace restore

`SettingsScreen` SHALL render a destructive-styled "Hapus Akun" affordance (this row is intentionally absent from mockup frame 16 — a docs-vs-mockup divergence recorded in `design.md`; `docs/03-UX-Design.md` § Account Deletion governs behavior: "Hapus Akun button in Settings"). Activating it SHALL present a confirmation dialog (all copy via `:shared:resources`) explaining the 30-day grace, that the account can be restored within the window, that old posts, replies and chat messages stay stored without the user's name (`account-hard-delete-worker` retains authored content), and that deleting the account does NOT stop a Premium subscription: the user has to cancel it in the store, named by `store_name_android` / `store_name_ios`. The hard-delete worker contacts neither the store nor RevenueCat, so the dialog SHALL NOT suggest otherwise. The body SHALL scroll, so that the sentence about the subscription stays reachable at 200% text size. Confirming SHALL issue `POST /api/v1/account/deletion-request` through the standard mobile data seam (an `AccountDeletionApiClient` → `AccountDeletionRepository` → sealed outcome, per docs/11 § 2.6 — NOT a second bespoke networking pattern). A terminal `401` SHALL route to the sign-in surface; a retryable error SHALL surface a non-trapping in-screen error. No user-visible UI string SHALL be a hardcoded literal.

#### Scenario: Confirming deletion issues the request
- **GIVEN** `SettingsScreen` over a MockEngine recording requests, with the Hapus Akun confirmation dialog shown
- **WHEN** the confirm affordance is activated and the server responds success
- **THEN** exactly one `POST /api/v1/account/deletion-request` request was recorded AND a scheduled-deletion state is reflected in the UI

#### Scenario: The dialog says what stays after the deletion
- **WHEN** the Hapus Akun confirmation dialog is shown
- **THEN** its body says that old posts, replies and chat messages stay stored without the user's name

#### Scenario: The dialog says that a subscription keeps running
- **GIVEN** `SettingsScreen` on Android
- **WHEN** the Hapus Akun confirmation dialog is shown
- **THEN** its body says that the Premium subscription does not stop with the account AND that the user cancels it in Google Play AND the body can be scrolled

#### Scenario: Cancelling the confirmation issues nothing
- **GIVEN** the Hapus Akun confirmation dialog shown
- **WHEN** the cancel affordance is activated
- **THEN** no outbound request is recorded and the dialog dismisses

#### Scenario: A 401 on the deletion request routes to sign-in
- **GIVEN** a MockEngine returning `POST /api/v1/account/deletion-request` → `401`
- **WHEN** the user confirms deletion
- **THEN** a navigation event routing to the sign-in surface is emitted

#### Scenario: No hardcoded strings in the deletion affordance
- **WHEN** the account-deletion affordance + dialog sources are scanned for user-visible text
- **THEN** every label/title/body/confirm/cancel resolves through `Res.string.*`

### Requirement: A pending deletion shows a non-blocking restore banner

When the account has a pending deletion (`GET /api/v1/account/deletion-request` reports a scheduled hard-delete), `SettingsScreen` SHALL show a **non-blocking** banner stating the account is scheduled for deletion and the restore-by date (`scheduled_hard_delete_at`, formatted via `:shared:resources`), with a "Batalkan" action that issues `DELETE /api/v1/account/deletion-request` to restore. The account is otherwise fully functional during grace (the deletion request is NOT a suspension — see `account-deletion`). A successful cancel SHALL clear the banner; a failed cancel SHALL keep the banner and surface a non-trapping error (no optimistic clear).

The banner is the first thing on the screen and "Hapus akun" the last row. When the user confirms a deletion on this screen and the server schedules it, the screen SHALL therefore scroll to the banner, once. A deletion that was already pending when the screen opened SHALL NOT move the list, and neither SHALL coming back to the screen afterwards, also when a finger on the list stopped the scroll.

#### Scenario: Pending deletion renders the restore banner with the deadline
- **GIVEN** a MockEngine returning `GET /api/v1/account/deletion-request` → a pending schedule with a `scheduled_hard_delete_at`
- **WHEN** `SettingsScreen` is rendered
- **THEN** a non-blocking banner is shown referencing the restore-by date AND a "Batalkan" action is present

#### Scenario: Batalkan restores the account and clears the banner
- **GIVEN** the restore banner shown and a MockEngine recording requests
- **WHEN** "Batalkan" is activated and the server responds success
- **THEN** exactly one `DELETE /api/v1/account/deletion-request` was recorded AND the banner is cleared

#### Scenario: A failed cancel keeps the banner
- **GIVEN** the restore banner shown and a MockEngine returning `DELETE /api/v1/account/deletion-request` → `500`
- **WHEN** "Batalkan" is activated
- **THEN** the banner remains AND a non-trapping error is surfaced (no optimistic clear, no crash)

#### Scenario: No pending deletion renders no banner
- **GIVEN** a MockEngine returning `GET /api/v1/account/deletion-request` → no pending schedule
- **WHEN** `SettingsScreen` is rendered
- **THEN** no scheduled-deletion banner is shown

#### Scenario: Confirming a deletion brings the banner into view
- **GIVEN** `SettingsScreen` scrolled down to "Hapus akun"
- **WHEN** the user confirms the deletion and the server responds with a schedule
- **THEN** the restore banner is within the visible part of the screen AND the list can be scrolled down again afterwards

#### Scenario: Coming back to the screen leaves the list where it was
- **GIVEN** a deletion confirmed on `SettingsScreen` AND the user has scrolled down again since
- **WHEN** the screen leaves the composition and comes back
- **THEN** the list is where the user left it

### Requirement: The account-deletion data seam follows the established ApiClient → Repository → sealed-Outcome pattern

The account-deletion request / cancel / status calls SHALL be implemented behind the project's standard mobile data seam (an `AccountDeletionApiClient`, an `AccountDeletionRepository`, and a sealed `AccountDeletionOutcome` of success / terminal-401 / retryable-error), reusing the `Auth { bearer }`-interceptor `HttpClient` — NOT a second bespoke networking pattern (anti-patchwork, docs/11 Pattern Registry). Its state holder SHALL resolve via `viewModel { }` at the `SettingsRoute` NavEntry scope through the existing Koin module. The seam SHALL never log the bearer token, the JWT `sub`, or request/response bodies.

#### Scenario: The deletion seam resolves from Koin
- **WHEN** the Koin graph is validated for the settings module
- **THEN** the account-deletion state holder resolves with `AccountDeletionApiClient` / `AccountDeletionRepository` dependencies satisfied

#### Scenario: The deletion seam logs no token or sub
- **WHEN** the account-deletion seam sources are scanned
- **THEN** no logging call site passes the bearer token, the `Authorization` header, or the JWT `sub` as a logged argument

#### Scenario: An iOS flow test exercises the account-deletion path
- **WHEN** inspecting `mobile/app/src/iosTest/...`
- **THEN** an iOS flow test exists exercising the Hapus-Akun → confirm path (and the restore banner) on the simulator with Kotlin/Native-legal test function names (mirroring the existing settings iOS flow test; `commonTest`/Kotest does not run on Native)

### Requirement: Suspension countdown is explicitly out of scope

This `mobile-settings` capability SHALL NOT implement a suspension-countdown surface — it lacks a usable client read path (suspension is surfaced only at the auth/write-403 boundary with no client read endpoint), so shipping it now would ship a dead control. **The notification chat-preview toggle is NO LONGER out of scope** — as of `mobile-push-message-handling` its preference store (`NotificationContentPreference`) exists on-device, and the row is shipped per the "Backed rows are wired…" requirement below (via the `mobile-notification-preview-toggle` change, closing follow-up [#431](https://github.com/aditrioka/nearyou-id/issues/431)). **Data export ("Unduh Data Saya") is NO LONGER out of scope** — as of `account-data-export` it has a real backend (`POST` / `GET /api/v1/account/export`) and is shipped per the "Settings offers data export" requirement below (via the `mobile-data-export-entry` change). **Account deletion ("Hapus Akun") is also NO LONGER out of scope** — as of `account-deletion-tombstone` it has a real backend (`POST` / `DELETE` / `GET /api/v1/account/deletion-request`) and is shipped per the "Settings offers account deletion" requirement below. Each still-deferred surface SHALL be tracked by a follow-up GitHub issue (label `follow-up` + `mobile`).

#### Scenario: No suspension-countdown control is rendered

- **WHEN** `SettingsScreen` is rendered and its tree inspected
- **THEN** it contains no suspension-countdown control (that surface remains deferred, not shipped as a dead row) — but it DOES contain the notification chat-preview toggle (see the "Backed rows are wired…" requirement), the data-export ("Unduh Data Saya") affordance (see the "Settings offers data export" requirement) AND the account-deletion ("Hapus Akun") affordance (see the account-deletion requirement)

### Requirement: A data-export request shows non-blocking status driven by GET /api/v1/account/export

On screen open `SettingsScreen` SHALL seed the data-export status via `GET /api/v1/account/export` and SHALL reflect the caller's latest request as a **non-blocking** affordance/banner, with copy + dates formatted via `:shared:resources`. The status projection SHALL be status-driven with no generic fallthrough over the shipped vocabulary: `none` → only the request affordance is offered (no banner); `pending`/`processing` → a non-blocking "sedang diproses" state AND the request is NOT re-issuable (single-active); `ready` → a banner referencing the download deadline (`downloadExpiresAt`) with an affordance to open the freshly-signed `downloadUrl` the read returns (the in-app path the `account-data-export` GET requirement provides, and the only place where the user gets the link); `expired`/`failed` → a note allowing a fresh request. A `GET` failure (`5xx`/IO) SHALL surface the screen's error state (no crash); a terminal `401` on the read SHALL route to the sign-in surface. The seam SHALL never display or log the `downloadUrl` beyond handing it to the platform open-URL affordance, and SHALL NOT persist it to DataStore / preferences / disk / any cache — it is held only transiently in UI state for the duration of the open-URL hand-off.

#### Scenario: A ready export shows the deadline and an in-app download affordance

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `{"status":"ready","downloadExpiresAt":"2026-07-01T00:00:00Z","downloadUrl":"https://r2.example/signed"}`
- **WHEN** `SettingsScreen` is rendered
- **THEN** a non-blocking banner is shown referencing the restore-by/download deadline AND an affordance to open the signed download is present

#### Scenario: A pending export is shown as in-progress and is not re-issuable

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `{"status":"processing"}` and recording requests
- **WHEN** `SettingsScreen` is rendered and the user attempts to start another export
- **THEN** a non-blocking "sedang diproses" state is shown AND no second `POST /api/v1/account/export` is recorded

#### Scenario: No prior export renders the request affordance and no banner

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `{"status":"none"}`
- **WHEN** `SettingsScreen` is rendered
- **THEN** the "Unduh Data Saya" request affordance is offered AND no status banner is shown

#### Scenario: An expired export allows a fresh request

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `{"status":"expired"}`
- **WHEN** `SettingsScreen` is rendered
- **THEN** a re-request affordance is offered (the export is no longer single-active-locked)

#### Scenario: A failed export allows a fresh request that issues a new POST

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `{"status":"failed"}` and recording requests
- **WHEN** `SettingsScreen` is rendered, the user starts a new export, confirms, and the server responds `202`
- **THEN** the re-request affordance is offered (the export is not single-active-locked after a failed run) AND exactly one new `POST /api/v1/account/export` is recorded

#### Scenario: A failed status read surfaces an error, not a crash

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `500`
- **WHEN** `SettingsScreen` loads
- **THEN** the screen renders its error state (no crash, no sign-in redirect)

#### Scenario: A 401 on the status read routes to sign-in

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `401`
- **WHEN** `SettingsScreen` loads
- **THEN** a navigation event routing to the sign-in surface is emitted AND no status banner is rendered

### Requirement: The data-export seam follows the established ApiClient → Repository → sealed-Outcome pattern

The data-export request / status calls SHALL be implemented behind the project's standard mobile data seam (a `DataExportApiClient`, a `DataExportRepository`, and a sealed `DataExportOutcome` of success / terminal-401 / retryable-error), reusing the `Auth { bearer }`-interceptor `HttpClient` — NOT a second bespoke networking pattern (anti-patchwork, docs/11 Pattern Registry; this mirrors the shipped account-deletion seam in the same screen). Its state holder SHALL resolve via `viewModel { }` at the `SettingsRoute` NavEntry scope through the existing Koin module. The response DTOs SHALL match the shipped wire shape field-for-field, parsed with `ignoreUnknownKeys`: `DataExportRequestResponse { requestId: String, status: String }` (the `POST` 202 body) and `DataExportStatusResponse { status: String, downloadExpiresAt: String? = null, downloadUrl: String? = null }` (the `GET` 200 body) — all bare camelCase (the shipped `AccountDataExportRoutes.kt` wire). The seam SHALL never log the bearer token, the `Authorization` header, the JWT `sub`, the `downloadUrl`, or request/response bodies.

#### Scenario: Data-export DTOs parse the shipped wire shape

- **WHEN** the canonical `GET /api/v1/account/export` JSON (camelCase `status`/`downloadExpiresAt`/`downloadUrl`) and `POST` JSON (camelCase `requestId`/`status`) are decoded by `DataExportStatusResponse` / `DataExportRequestResponse`
- **THEN** the fields populate correctly AND an unknown extra key does not fail the parse (`ignoreUnknownKeys`)

#### Scenario: The data-export seam resolves from Koin

- **WHEN** the Koin graph is validated for the settings module
- **THEN** the data-export state holder resolves with `DataExportApiClient` / `DataExportRepository` dependencies satisfied

#### Scenario: The data-export seam logs no token, sub, or download URL

- **WHEN** the data-export seam sources are scanned
- **THEN** no logging call site passes the bearer token, the `Authorization` header, the JWT `sub`, or the `downloadUrl` as a logged argument

#### Scenario: The signed download URL is not persisted

- **WHEN** the data-export seam + `SettingsDataExportViewModel` sources are scanned
- **THEN** no call site writes the `downloadUrl` to DataStore / preferences / disk / any cache — it is held only transiently in UI state for the open-URL hand-off

#### Scenario: A retryable error surfaces an error outcome, not a crash

- **GIVEN** a MockEngine returning `GET /api/v1/account/export` → `500`
- **WHEN** the repository maps the response
- **THEN** it emits the retryable-error outcome (no crash, no sign-in redirect)

#### Scenario: commonTest covers the data-export DTO parse, status projections, and Koin resolution

- **WHEN** inspecting the `commonTest` sources
- **THEN** tests exist for the data-export DTO parse (camelCase wire + unknown-key tolerance), the status UI-state projections over the full vocabulary (`none`/`pending`/`processing`/`ready`/`expired`/`failed`), and the data-export Koin resolution

#### Scenario: A Robolectric SettingsScreen test covers the data-export path and is Release-excluded

- **WHEN** inspecting the mobile test sources and `mobile/app/src/build.gradle.kts` test-exclude list
- **THEN** `SettingsScreenTest` covers the data-export path (row → dialog → `POST` recorded; cancel → nothing; `ready` → banner with deadline + download affordance; `401` → sign-in) AND remains named in the Release-variant test-exclude list

#### Scenario: An iOS flow test exercises the data-export path

- **WHEN** inspecting `mobile/app/src/iosTest/...`
- **THEN** an iOS flow test exists exercising the open-settings → "Unduh Data Saya" → confirm path on the simulator with Kotlin/Native-legal test function names (mirroring the existing settings iOS flow test; `commonTest`/Kotest does not run on Native)

### Requirement: Settings offers the read-receipts switch

The Privasi section SHALL render a Material 3 `Switch` row placed right after "Tampilkan preview pesan chat di notifikasi". The row has:
- the leading icon `Res.drawable.ic_done_all`;
- the title `stringResource(Res.string.settings_row_read_receipts)` ("Tanda dibaca");
- the subtitle `stringResource(Res.string.settings_row_read_receipts_sub)` ("Kalau dimatikan, kamu juga tidak melihat tanda dibaca orang lain").

It SHALL be available to every tier, with no Premium gate and no upsell.

**Seed.** The row is seeded on screen open by `GET /api/v1/user/read-receipts`. Until that read succeeds, the row SHALL be disabled and SHALL draw no switch, so it never shows an assumed on or off, and a tap SHALL send no request. A failed seed leaves it that way until the screen is opened again.

**Toggle.** Once seeded, toggling SHALL send exactly one `PATCH /api/v1/user/read-receipts` with `{"readReceipts": <new value>}` and show the new value at once. While that write is in flight, further taps SHALL be ignored. A failed write (any non-200 or a transport failure) SHALL restore the previous value and show `stringResource(Res.string.settings_read_receipts_error)` in a snackbar.

**Seam.** The data seam SHALL copy the hide-distance one: a read-receipts API client and repository registered in the DI module, and the `SettingsViewModel` toggle with its re-tap guard, optimistic value and rollback. It SHALL NOT add a second toggle pattern.

#### Scenario: The row seeds from the server

- **GIVEN** a MockEngine answering `GET /api/v1/user/read-receipts` with `{"readReceipts": false}`
- **WHEN** `SettingsScreen` is composed
- **THEN** the "Tanda dibaca" switch is enabled and off

#### Scenario: Turning receipts off issues one PATCH

- **GIVEN** the row seeded on, and a MockEngine recording requests that answers the PATCH with `200`
- **WHEN** the switch is toggled
- **THEN** exactly one `PATCH /api/v1/user/read-receipts` with body `{"readReceipts": false}` is recorded AND the switch shows off

#### Scenario: A failed write reverts and shows the error

- **GIVEN** the row seeded on and a MockEngine answering the PATCH with `500`
- **WHEN** the switch is toggled
- **THEN** the switch returns to on AND the snackbar shows the `settings_read_receipts_error` text

#### Scenario: A failed seed leaves the row disabled without a switch

- **GIVEN** a MockEngine answering the GET with `500`
- **WHEN** `SettingsScreen` is composed and the row is tapped
- **THEN** the row is disabled AND it draws no switch (no on or off state) AND no `PATCH /api/v1/user/read-receipts` is recorded

#### Scenario: A Free caller can change it

- **GIVEN** a Free caller with the row seeded on
- **WHEN** the switch is toggled
- **THEN** the PATCH is sent AND no Premium upsell or activating notice is shown

#### Scenario: A second tap during the write is ignored

- **GIVEN** the row seeded on and a PATCH that has not answered yet
- **WHEN** the switch is tapped twice more
- **THEN** exactly one PATCH has been recorded

### Requirement: The legal rows open the published pages

Lainnya SHALL have one row for each legal page, "Ketentuan Layanan" (`legal_terms`) and "Kebijakan Privasi" (`legal_privacy_policy`), in that order and next to each other. They SHALL open `https://nearyou.id/ketentuan-layanan` and `https://nearyou.id/kebijakan-privasi` via the platform's external-link mechanism; the addresses and the names are the ones the age check uses (`mobile-age-gate` § "Creating an account accepts the terms and the privacy policy"). The rows perform no backend call. When no app on the device can open an address, the tap SHALL do nothing and the page stays; the same holds for "Buka unduhan" in the data-export banner.

#### Scenario: Each legal row opens its own page

- **GIVEN** `SettingsScreen` with a recording external-link handler
- **WHEN** "Ketentuan Layanan" and then "Kebijakan Privasi" are activated
- **THEN** the handler receives `https://nearyou.id/ketentuan-layanan` and then `https://nearyou.id/kebijakan-privasi` AND no backend request is issued AND no row named "Ketentuan & kebijakan privasi" exists

#### Scenario: Without an app for the address the page stays

- **GIVEN** an external-link handler that throws, as Android's does when no app can open the address
- **WHEN** a legal row is activated, or "Buka unduhan" while an export is ready
- **THEN** Pengaturan is still shown and the app does not close

### Requirement: Settings offers data export and says where the link appears

`SettingsScreen` SHALL render a non-destructive "Unduh Data Saya" affordance (this row is intentionally absent from mockup frame 16 — a docs-vs-mockup divergence recorded in `design.md` § D5, mirroring the "Hapus Akun" precedent; `docs/03-UX-Design.md` § Data Export governs behavior: "Settings > Unduh Data Saya"; all copy via `:shared:resources` Compose Multiplatform Resources, no hardcoded literals). This row is **no longer a deferred "Segera hadir" row**. Activating it SHALL present a confirmation dialog whose body carries the Bahasa disclosure of `docs/03-UX-Design.md` § Data Export, word for word: "Kami siapkan file datamu paling lama 7 hari, lalu mengabari lewat notifikasi di aplikasi. Tautannya muncul di Pengaturan dan berlaku 24 jam. Kami tidak mengirim email." The body SHALL NOT promise an email: the server stores no email address for a user, so the worker skips that step (`reason=no_email`). Confirming SHALL issue `POST /api/v1/account/export` through the standard mobile data seam (a `DataExportApiClient` → `DataExportRepository` → sealed outcome, per docs/11 § 2.6 — NOT a second bespoke networking pattern). Cancelling the dialog SHALL issue no request. A terminal `401` SHALL route to the sign-in surface; a retryable error (`5xx`/IO) SHALL surface a non-trapping in-screen error (no crash, no optimistic stick). The request is **single-active** server-side (the endpoint is idempotent — an existing `pending`/`processing` request is returned, not duplicated), so the UI SHALL NOT re-issue a `POST` while a request is already in progress (see the status requirement).

#### Scenario: Confirming export issues the request

- **GIVEN** `SettingsScreen` over a MockEngine recording requests, with the data-export confirmation dialog shown
- **WHEN** the confirm affordance is activated and the server responds `202` with `{"requestId":"…","status":"pending"}`
- **THEN** exactly one `POST /api/v1/account/export` request was recorded AND a pending/in-progress state is reflected in the UI

#### Scenario: The dialog names the app, not email, as the place of the link

- **WHEN** the data-export confirmation dialog is shown
- **THEN** its body is the `docs/03-UX-Design.md` § Data Export sentence, word for word

#### Scenario: Cancelling the confirmation issues nothing

- **GIVEN** the data-export confirmation dialog shown
- **WHEN** the cancel affordance is activated
- **THEN** no outbound request is recorded and the dialog dismisses

#### Scenario: A 401 on the export request routes to sign-in

- **GIVEN** a MockEngine returning `POST /api/v1/account/export` → `401`
- **WHEN** the user confirms the export
- **THEN** a navigation event routing to the sign-in surface is emitted

#### Scenario: No hardcoded strings in the data-export affordance

- **WHEN** the data-export row + confirmation dialog sources are scanned for user-visible text
- **THEN** every label/title/body/confirm/cancel resolves through `Res.string.*`

