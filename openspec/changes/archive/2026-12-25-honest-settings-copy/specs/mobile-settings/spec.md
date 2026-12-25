## RENAMED Requirements

- FROM: `### Requirement: Settings offers data export with the canonical email-delivery disclosure`
- TO: `### Requirement: Settings offers data export and says where the link appears`

## MODIFIED Requirements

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
