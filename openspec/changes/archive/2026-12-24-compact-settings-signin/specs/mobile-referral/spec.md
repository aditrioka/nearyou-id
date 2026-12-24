## MODIFIED Requirements

### Requirement: ReferralScreen displays the invite code with a copy action

`ReferralScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/referral/ReferralScreen.kt`) SHALL display the user's shareable invite code (the `inviteCode` from the referral read) prominently AND SHALL provide a copy-to-clipboard action (Compose `LocalClipboardManager`, commonMain) labelled via a `:shared:resources` string. Tapping the copy action SHALL place the invite code on the clipboard. The code SHALL stand under its heading in one row with the copy action, an outlined pill at the end of the row; when large text does not fit beside it, the pill SHALL move below the code. Neither the code nor the label is ever cut or broken over two lines. All UI copy SHALL come from `:shared:resources` CMP Resources (no hardcoded UI string literals). The screen SHALL render under `NearYouTheme` and reuse the Settings sub-surface visual idiom (the `ConsentSettingsScreen` / `BlockedUsersScreen` precedent), per the `mobile-design-system` substrate: its loading and failed states come from the shared list-state kit, and the failed state shows `error_generic` with a `cta_retry` button (mockup frame 20 "Undang teman" of `dev/mockups/nearyou-screens-mockup.html` mirrors this surface).

#### Scenario: Loaded screen renders the invite code and a copy action
- **GIVEN** the referral state has loaded with `inviteCode = "a3f7k2mq"`
- **WHEN** `ReferralScreen` is composed
- **THEN** the rendered tree contains a node displaying `"a3f7k2mq"` AND a clickable copy action whose label sources from `Res.string.<referral copy action key>`

#### Scenario: Tapping copy places the code on the clipboard
- **GIVEN** a loaded `ReferralScreen` with `inviteCode = "a3f7k2mq"`
- **WHEN** the copy action is tapped
- **THEN** the clipboard content is `"a3f7k2mq"`

#### Scenario: No hardcoded UI strings in the referral surface source
- **WHEN** inspecting `ReferralScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

#### Scenario: Code and copy action share a row
- **GIVEN** a loaded `ReferralScreen` on a 360 dp wide screen at font scale 1.0
- **WHEN** the screen is shown
- **THEN** the copy action is beside the code, at the end of the row

#### Scenario: Large text moves the copy action below the code
- **GIVEN** a loaded `ReferralScreen` on a 320 dp wide screen at font scale 2.0
- **WHEN** the screen is shown
- **THEN** the code is on one line AND the copy action is completely visible below it

### Requirement: ReferralScreen shares the invite code through the system share menu

In the loaded state, `ReferralScreen` SHALL show a "Bagikan" action as a wide button below the progress, labelled via a `:shared:resources` string. One tap SHALL open the platform's own share menu once, with the text of the `:shared:resources` string `referral_share_message` with the user's invite code filled in. While the code is loading or failed to load, the action SHALL NOT be shown and nothing SHALL be shared. The copy action stays available with it.

The shared text SHALL contain the invite code and SHALL say that it is entered at sign-up. It SHALL NOT promise a reward, because the reward depends on conditions the sender cannot see (`docs/01-Business.md` § Referral System), and it SHALL NOT contain a link while no public store page or website exists.

The share menu SHALL be opened through a commonMain `TextSharer` interface with one implementation per platform, bound in each platform's Koin module (`docs/11-Engineering-Standards.md` § 2.5):
- Android: `Intent.ACTION_SEND` with type `text/plain`, through the system chooser.
- iOS: `UIActivityViewController`, with a popover anchor set before it is presented whenever it has a popover controller, so it opens on an iPad.

Like the rest of the surface, the action SHALL be available to all tiers.

#### Scenario: One tap shares the invitation once
- **GIVEN** a loaded `ReferralScreen` with `inviteCode = "a3f7k2mq"` and a fake `TextSharer`
- **WHEN** "Bagikan" is tapped once
- **THEN** the sharer receives exactly one call, with the text "Yuk, gabung di NearYouID! Masukkan kode undanganku saat mendaftar: a3f7k2mq"

#### Scenario: Nothing can be shared before the code is loaded
- **GIVEN** a `ReferralScreen` whose referral state is loading, or failed to load
- **WHEN** the screen is composed
- **THEN** no "Bagikan" action is shown AND the sharer receives no call

#### Scenario: The shared text promises no reward and has no link
- **WHEN** inspecting the text passed to the sharer
- **THEN** it contains neither "Premium" nor "http"

#### Scenario: Android opens the system chooser with plain text
- **GIVEN** a foreground Activity
- **WHEN** the Android `TextSharer` shares a text
- **THEN** that Activity starts exactly one `ACTION_CHOOSER` intent wrapping an `ACTION_SEND` intent of type `text/plain` whose `EXTRA_TEXT` is the text

#### Scenario: Android without a foreground Activity does nothing
- **GIVEN** no Activity in the foreground
- **WHEN** the Android `TextSharer` shares a text
- **THEN** no intent is started AND no exception is thrown

#### Scenario: The iOS popover is anchored to the presenting view
- **WHEN** the iOS anchoring function is applied to a popover controller and a presenting view
- **THEN** the popover's source view is the presenting view AND it allows no arrow

#### Scenario: The iOS sharer anchors before it presents
- **WHEN** inspecting the source of the iOS `TextSharer`
- **THEN** it applies the anchoring function to the share menu's popover controller before it presents the share menu

#### Scenario: The sharer resolves from the app's own Koin graph
- **WHEN** the app's Koin graph is started on Android and on iOS
- **THEN** `TextSharer` resolves to that platform's implementation
