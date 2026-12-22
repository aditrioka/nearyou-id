## RENAMED Requirements

- FROM: `### Requirement: Native share-sheet is deferred to a follow-up`
- TO: `### Requirement: ReferralScreen shares the invite code through the system share menu`

## MODIFIED Requirements

### Requirement: ReferralScreen shares the invite code through the system share menu

In the loaded state, `ReferralScreen` SHALL show a "Bagikan" action next to the copy action, labelled via a `:shared:resources` string. One tap SHALL open the platform's own share menu once, with the text of the `:shared:resources` string `referral_share_message` with the user's invite code filled in. While the code is loading or failed to load, the action SHALL NOT be shown and nothing SHALL be shared. The copy action stays available beside it.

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
